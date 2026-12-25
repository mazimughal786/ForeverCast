package com.forevercast.app

import com.forevercast.app.model.ContainerFormat
import com.forevercast.app.streaming.MpegTsAnalyzer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

class MpegTsAnalyzerTest {

    @Test
    fun detectsSyncBytesAndStripsId3Prefix() {
        val id3 = ByteArray(14)
        id3[0] = 'I'.code.toByte()
        id3[1] = 'D'.code.toByte()
        id3[2] = '3'.code.toByte()
        id3[9] = 4 // tag payload size = 4 -> total header = 14 bytes

        val packets = ByteArray(188 * 5) { 0x11 }
        for (i in 0 until 5) {
            packets[i * 188] = 0x47
            packets[i * 188 + 1] = i.toByte()
        }
        val combined = id3 + packets

        assertEquals(14, MpegTsAnalyzer.findSyncOffset(combined))
        assertTrue(MpegTsAnalyzer.isMpegTs(combined))

        val out = ByteArrayOutputStream()
        val written = MpegTsAnalyzer.copyAlignedTsPackets(ByteArrayInputStream(combined), out)
        assertEquals((188 * 5).toLong(), written)
        val result = out.toByteArray()
        assertEquals(0x47.toByte(), result[0])
        assertEquals(0.toByte(), result[1])
        assertEquals(0x47.toByte(), result[188])
    }

    @Test
    fun rejectsNonTsData() {
        val junk = ByteArray(1000) { (it % 256).toByte() }
        assertFalse(MpegTsAnalyzer.isMpegTs(junk))
        val out = ByteArrayOutputStream()
        assertEquals(-1L, MpegTsAnalyzer.copyAlignedTsPackets(ByteArrayInputStream(junk), out))
    }

    @Test
    fun detectsContainerFormats() {
        val m3u8 = "#EXTM3U\n#EXT-X-VERSION:3".toByteArray()
        assertEquals(ContainerFormat.HLS_PLAYLIST, MpegTsAnalyzer.detectContainerFormat("http://x/a", null, m3u8, m3u8.size))

        val mp4 = byteArrayOf(0, 0, 0, 24, 'f'.code.toByte(), 't'.code.toByte(), 'y'.code.toByte(), 'p'.code.toByte(), 'i'.code.toByte(), 's'.code.toByte(), 'o'.code.toByte(), 'm'.code.toByte())
        assertEquals(ContainerFormat.MP4, MpegTsAnalyzer.detectContainerFormat("video.bin", null, mp4, mp4.size))

        assertEquals(ContainerFormat.MPEG_TS, MpegTsAnalyzer.detectContainerFormat("http://x/live/ch1.ts?a=1", null))
        assertEquals(ContainerFormat.HLS_PLAYLIST, MpegTsAnalyzer.detectContainerFormat("http://x/live/ch1", "application/vnd.apple.mpegurl"))
        assertEquals(ContainerFormat.MKV_WEBM, MpegTsAnalyzer.detectContainerFormat("movie.mkv", null))
    }

    @Test
    fun encodesPtsAndCrcDeterministically() {
        // Known standard PAT CRC32 check: section bytes for program 1 -> PMT PID 0x1000
        val pat = byteArrayOf(
            0x00, 0xB0.toByte(), 0x0D, 0x00, 0x01, 0xC1.toByte(),
            0x00, 0x00, 0x00, 0x01, 0xF0.toByte(), 0x00
        )
        val crc = MpegTsAnalyzer.crc32Mpeg2(pat, 0, pat.size)
        // Appending the CRC to the section and computing CRC again MUST yield 0
        val patWithCrc = pat + byteArrayOf(
            ((crc ushr 24) and 0xFF).toByte(),
            ((crc ushr 16) and 0xFF).toByte(),
            ((crc ushr 8) and 0xFF).toByte(),
            (crc and 0xFF).toByte()
        )
        assertEquals(0, MpegTsAnalyzer.crc32Mpeg2(patWithCrc, 0, patWithCrc.size))

        val pts = MpegTsAnalyzer.encodePtsDts(90_000L, 0x20)
        assertEquals(5, pts.size)
        assertEquals(0x21.toByte(), pts[0])
        assertEquals(0x01.toByte(), (pts[4].toInt() and 0x01).toByte())
    }
}
