package com.forevercast.app

import com.forevercast.app.streaming.ByteArraySource
import com.forevercast.app.streaming.Mp4ToMpegTsRemuxer
import com.forevercast.app.streaming.MpegTsAnalyzer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream

class Mp4ToMpegTsRemuxerTest {

    @Test
    fun inspectsAndRemuxesSyntheticH264AacMp4ToValidMpegTs() {
        val fakeIdrNalu = byteArrayOf(0x65, 0x88.toByte(), 0x84.toByte(), 0x00, 0x11, 0x22)
        val fakeVideoSample = u32be(fakeIdrNalu.size) + fakeIdrNalu
        val fakeAacFrame = byteArrayOf(0x21, 0x1A, 0x55, 0x66)
        val mdatPayload = fakeVideoSample + fakeAacFrame

        // Build minimal valid MP4 so chunk offsets point straight into mdat
        val mp4Placeholder = buildSyntheticMp4(videoOffset = 0, audioOffset = fakeVideoSample.size, videoSample = fakeVideoSample, audioSample = fakeAacFrame)
        val mdatOffset = findBoxPayloadOffset(mp4Placeholder, "mdat")
        val mp4Bytes = buildSyntheticMp4(
            videoOffset = mdatOffset,
            audioOffset = mdatOffset + fakeVideoSample.size,
            videoSample = fakeVideoSample,
            audioSample = fakeAacFrame
        )

        val inspection = Mp4ToMpegTsRemuxer.inspect(ByteArraySource(mp4Bytes))
        assertTrue(inspection.canRemuxToMpegTs)
        assertEquals("avc1", inspection.videoCodec)
        assertEquals("mp4a", inspection.audioCodec)
        assertEquals(1280, inspection.width)
        assertEquals(720, inspection.height)

        val out = ByteArrayOutputStream()
        Mp4ToMpegTsRemuxer.remuxToMpegTs(ByteArraySource(mp4Bytes), out)
        val ts = out.toByteArray()

        assertTrue("Output must be non-empty", ts.isNotEmpty())
        assertEquals("Output length must be an exact multiple of 188 bytes", 0, ts.size % 188)

        val packetCount = ts.size / 188
        var foundPat = false
        var foundPmt = false
        var foundVideo = false
        var foundAudio = false

        for (i in 0 until packetCount) {
            val base = i * 188
            assertEquals("Packet $i missing 0x47 sync byte", 0x47.toByte(), ts[base])
            val pid = ((ts[base + 1].toInt() and 0x1F) shl 8) or (ts[base + 2].toInt() and 0xFF)
            when (pid) {
                0x0000 -> {
                    foundPat = true
                    // Verify PAT MPEG-2 CRC32 evaluates to 0 over section + CRC
                    val sectionLen = ((ts[base + 6].toInt() and 0x0F) shl 8) or (ts[base + 7].toInt() and 0xFF)
                    assertEquals(0, MpegTsAnalyzer.crc32Mpeg2(ts, base + 5, 3 + sectionLen))
                }
                0x1000 -> {
                    foundPmt = true
                    val sectionLen = ((ts[base + 6].toInt() and 0x0F) shl 8) or (ts[base + 7].toInt() and 0xFF)
                    assertEquals(0, MpegTsAnalyzer.crc32Mpeg2(ts, base + 5, 3 + sectionLen))
                }
                0x0100 -> foundVideo = true
                0x0101 -> foundAudio = true
            }
        }
        assertTrue("Missing PAT packet", foundPat)
        assertTrue("Missing PMT packet", foundPmt)
        assertTrue("Missing Video PES packet", foundVideo)
        assertTrue("Missing Audio PES packet", foundAudio)

        // Ensure Annex-B start code + AUD (00 00 00 01 09 F0) and ADTS sync (FF F1) appear in TS stream
        assertTrue(containsSequence(ts, byteArrayOf(0x00, 0x00, 0x00, 0x01, 0x09, 0xF0.toByte())))
        assertTrue(containsSequence(ts, byteArrayOf(0xFF.toByte(), 0xF1.toByte())))
    }

    companion object {
        fun buildSyntheticMp4(
            videoOffset: Int,
            audioOffset: Int,
            videoSample: ByteArray,
            audioSample: ByteArray
        ): ByteArray {
            val ftyp = box("ftyp", "isom".toByteArray() + u32be(512) + "isomiso2".toByteArray())

            // H.264 video track (avc1 + avcC)
            val sps = byteArrayOf(0x67, 0x42, 0x00, 0x1F)
            val pps = byteArrayOf(0x68, 0xCE.toByte(), 0x3C, 0x80.toByte())
            val avcC = box(
                "avcC",
                byteArrayOf(0x01, 0x42, 0x00, 0x1F, 0xFF.toByte(), 0xE1.toByte()) +
                    u16be(sps.size) + sps +
                    byteArrayOf(0x01) + u16be(pps.size) + pps
            )
            val avc1Header = ByteArray(78).also {
                it[24] = (1280 shr 8).toByte(); it[25] = (1280 and 0xFF).toByte()
                it[26] = (720 shr 8).toByte(); it[27] = (720 and 0xFF).toByte()
            }
            val avc1 = box("avc1", avc1Header + avcC)
            val vStsd = box("stsd", u32be(0) + u32be(1) + avc1)
            val vStts = box("stts", u32be(0) + u32be(1) + u32be(1) + u32be(3000))
            val vStsc = box("stsc", u32be(0) + u32be(1) + u32be(1) + u32be(1) + u32be(1))
            val vStsz = box("stsz", u32be(0) + u32be(0) + u32be(1) + u32be(videoSample.size))
            val vStco = box("stco", u32be(0) + u32be(1) + u32be(videoOffset))
            val vStss = box("stss", u32be(0) + u32be(1) + u32be(1))
            val vStbl = box("stbl", vStsd + vStts + vStsc + vStsz + vStco + vStss)
            val vMinf = box("minf", vStbl)
            val vMdhd = box("mdhd", u32be(0) + u32be(0) + u32be(0) + u32be(90000) + u32be(3000))
            val vHdlr = box("hdlr", u32be(0) + u32be(0) + "vide".toByteArray())
            val vTrak = box("trak", box("mdia", vMdhd + vHdlr + vMinf))

            // AAC audio track (mp4a + esds with 48kHz stereo AAC-LC AudioSpecificConfig 0x11 0x90)
            val dsi = byteArrayOf(0x05, 0x02, 0x11, 0x90.toByte())
            val decCfg = byteArrayOf(0x04, (13 + dsi.size).toByte()) + ByteArray(13) + dsi
            val esDesc = byteArrayOf(0x03, (3 + decCfg.size).toByte(), 0x00, 0x01, 0x00) + decCfg
            val esds = box("esds", u32be(0) + esDesc)
            val mp4a = box("mp4a", ByteArray(28) + esds)
            val aStsd = box("stsd", u32be(0) + u32be(1) + mp4a)
            val aStts = box("stts", u32be(0) + u32be(1) + u32be(1) + u32be(1024))
            val aStsc = box("stsc", u32be(0) + u32be(1) + u32be(1) + u32be(1) + u32be(1))
            val aStsz = box("stsz", u32be(0) + u32be(0) + u32be(1) + u32be(audioSample.size))
            val aStco = box("stco", u32be(0) + u32be(1) + u32be(audioOffset))
            val aStbl = box("stbl", aStsd + aStts + aStsc + aStsz + aStco)
            val aMinf = box("minf", aStbl)
            val aMdhd = box("mdhd", u32be(0) + u32be(0) + u32be(0) + u32be(48000) + u32be(1024))
            val aHdlr = box("hdlr", u32be(0) + u32be(0) + "soun".toByteArray())
            val aTrak = box("trak", box("mdia", aMdhd + aHdlr + aMinf))

            val moov = box("moov", vTrak + aTrak)
            val mdat = box("mdat", videoSample + audioSample)
            return ftyp + moov + mdat
        }

        private fun box(type: String, payload: ByteArray): ByteArray =
            u32be(8 + payload.size) + type.toByteArray(Charsets.ISO_8859_1) + payload

        private fun u16be(v: Int): ByteArray = byteArrayOf(((v ushr 8) and 0xFF).toByte(), (v and 0xFF).toByte())

        private fun u32be(v: Int): ByteArray = byteArrayOf(
            ((v ushr 24) and 0xFF).toByte(),
            ((v ushr 16) and 0xFF).toByte(),
            ((v ushr 8) and 0xFF).toByte(),
            (v and 0xFF).toByte()
        )

        private fun findBoxPayloadOffset(data: ByteArray, target: String): Int {
            var pos = 0
            while (pos + 8 <= data.size) {
                val size = ((data[pos].toInt() and 0xFF) shl 24) or
                    ((data[pos + 1].toInt() and 0xFF) shl 16) or
                    ((data[pos + 2].toInt() and 0xFF) shl 8) or
                    (data[pos + 3].toInt() and 0xFF)
                val name = String(data, pos + 4, 4, Charsets.ISO_8859_1)
                if (name == target) return pos + 8
                pos += size
            }
            error("Box $target not found")
        }

        private fun containsSequence(haystack: ByteArray, needle: ByteArray): Boolean {
            outer@ for (i in 0..(haystack.size - needle.size)) {
                for (j in needle.indices) {
                    if (haystack[i + j] != needle[j]) continue@outer
                }
                return true
            }
            return false
        }
    }
}
