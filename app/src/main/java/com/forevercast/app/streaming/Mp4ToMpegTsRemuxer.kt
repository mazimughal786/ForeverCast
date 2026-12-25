package com.forevercast.app.streaming

import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.channels.FileChannel

/**
 * Random-access source abstraction so Mp4ToMpegTsRemuxer works with FileChannel,
 * Android ParcelFileDescriptor, and ByteArray (for unit tests).
 */
interface SeekableSource : Closeable {
    val size: Long
    fun readAt(position: Long, buffer: ByteArray, offset: Int = 0, length: Int = buffer.size - offset): Int
}

class FileChannelSource(
    private val channel: FileChannel,
    private val closer: Closeable? = channel
) : SeekableSource {
    override val size: Long get() = channel.size()
    override fun readAt(position: Long, buffer: ByteArray, offset: Int, length: Int): Int {
        val bb = ByteBuffer.wrap(buffer, offset, length)
        var total = 0
        var pos = position
        while (total < length) {
            val n = channel.read(bb, pos)
            if (n <= 0) break
            total += n
            pos += n
        }
        return total
    }

    override fun close() {
        runCatching { closer?.close() }
    }

    companion object {
        fun open(file: File): FileChannelSource {
            val raf = RandomAccessFile(file, "r")
            return FileChannelSource(raf.channel, raf)
        }
    }
}

class ByteArraySource(private val data: ByteArray) : SeekableSource {
    override val size: Long get() = data.size.toLong()
    override fun readAt(position: Long, buffer: ByteArray, offset: Int, length: Int): Int {
        if (position >= data.size) return 0
        val avail = (data.size - position.toInt()).coerceAtMost(length)
        System.arraycopy(data, position.toInt(), buffer, offset, avail)
        return avail
    }

    override fun close() = Unit
}

data class Mp4Inspection(
    val videoCodec: String?,
    val audioCodec: String?,
    val width: Int,
    val height: Int,
    val durationMs: Long,
    val isFragmented: Boolean,
    val canRemuxToMpegTs: Boolean,
    val errorReason: String? = null
)

/**
 * Lightweight pure-Kotlin ISO-BMFF (MP4/M4V/MOV) to MPEG-TS remuxer for H.264 (AVC) + AAC streams.
 *
 * Avoids bundling heavy native FFmpeg binaries while delivering a genuine, standards-compliant
 * 188-byte `video/mp2t` stream (PAT, PMT, PCR, Annex-B H.264, ADTS AAC) for Forever Premium X.
 */
object Mp4ToMpegTsRemuxer {

    private const val PID_PAT = 0x0000
    private const val PID_PMT = 0x1000
    private const val PID_VIDEO = 0x0100
    private const val PID_AUDIO = 0x0101
    private const val STREAM_TYPE_H264 = 0x1B
    private const val STREAM_TYPE_AAC_ADTS = 0x0F
    private const val PTS_BASE_OFFSET = 90_000L // 1 second headroom for negative CTTS offsets

    private val AAC_SAMPLE_RATES = intArrayOf(
        96000, 88200, 64000, 48000, 44100, 32000,
        24000, 22050, 16000, 12000, 11025, 8000, 7350
    )

    private data class Box(val type: String, val start: Long, val dataStart: Long, val end: Long)

    private data class AvcConfig(
        val naluLengthSize: Int,
        val spsList: List<ByteArray>,
        val ppsList: List<ByteArray>
    )

    private data class AacConfig(
        val audioObjectType: Int,
        val sampleRateIndex: Int,
        val channelConfig: Int
    )

    private data class TrackInfo(
        val handlerType: String,
        val codecType: String,
        val timescale: Long,
        val duration: Long,
        val width: Int = 0,
        val height: Int = 0,
        val avcConfig: AvcConfig? = null,
        val aacConfig: AacConfig? = null,
        val sampleSizes: IntArray,
        val chunkOffsets: LongArray,
        val stscEntries: List<StscEntry>,
        val sttsEntries: List<SttsEntry>,
        val cttsEntries: List<CttsEntry>,
        val syncSamples: Set<Int> // 0-based sample indices; empty means all sync (audio)
    ) {
        val durationMs: Long
            get() = if (timescale > 0) (duration * 1000L) / timescale else 0L
    }

    private data class StscEntry(val firstChunk: Int, val samplesPerChunk: Int)
    private data class SttsEntry(val count: Int, val delta: Int)
    private data class CttsEntry(val count: Int, val offset: Int)

    private data class SampleLocation(
        val index: Int,
        val offset: Long,
        val size: Int,
        val dts90k: Long,
        val pts90k: Long,
        val isKeyframe: Boolean
    )

    private data class ParsedMp4(
        val videoTrack: TrackInfo?,
        val audioTrack: TrackInfo?,
        val unsupportedVideoCodec: String?,
        val unsupportedAudioCodec: String?,
        val isFragmented: Boolean
    )

    fun inspect(source: SeekableSource): Mp4Inspection {
        return try {
            val parsed = parseMp4(source)
            when {
                parsed.isFragmented -> Mp4Inspection(
                    videoCodec = parsed.videoTrack?.codecType ?: parsed.unsupportedVideoCodec,
                    audioCodec = parsed.audioTrack?.codecType ?: parsed.unsupportedAudioCodec,
                    width = parsed.videoTrack?.width ?: 0,
                    height = parsed.videoTrack?.height ?: 0,
                    durationMs = parsed.videoTrack?.durationMs ?: 0L,
                    isFragmented = true,
                    canRemuxToMpegTs = false,
                    errorReason = "Fragmented MP4 (moof/mvex) is not supported for direct TS remuxing."
                )
                parsed.videoTrack == null -> {
                    val found = parsed.unsupportedVideoCodec ?: "none"
                    Mp4Inspection(
                        videoCodec = parsed.unsupportedVideoCodec,
                        audioCodec = parsed.audioTrack?.codecType ?: parsed.unsupportedAudioCodec,
                        width = 0,
                        height = 0,
                        durationMs = 0L,
                        isFragmented = false,
                        canRemuxToMpegTs = false,
                        errorReason = "MP4 video codec '$found' is not H.264 (AVC). Forever Premium X requires H.264 in MPEG-TS."
                    )
                }
                else -> {
                    val audioWarning = if (parsed.audioTrack == null && parsed.unsupportedAudioCodec != null) {
                        "Audio codec '${parsed.unsupportedAudioCodec}' is not AAC; video will remux without audio."
                    } else null
                    Mp4Inspection(
                        videoCodec = parsed.videoTrack.codecType,
                        audioCodec = parsed.audioTrack?.codecType ?: parsed.unsupportedAudioCodec,
                        width = parsed.videoTrack.width,
                        height = parsed.videoTrack.height,
                        durationMs = parsed.videoTrack.durationMs,
                        isFragmented = false,
                        canRemuxToMpegTs = true,
                        errorReason = audioWarning
                    )
                }
            }
        } catch (e: Exception) {
            Mp4Inspection(
                videoCodec = null,
                audioCodec = null,
                width = 0,
                height = 0,
                durationMs = 0L,
                isFragmented = false,
                canRemuxToMpegTs = false,
                errorReason = "Could not inspect MP4: ${e.message ?: "invalid file structure"}"
            )
        }
    }

    /**
     * Remuxes an H.264 (+ optional AAC) MP4 from [source] directly into [output] as 188-byte MPEG-TS packets.
     */
    fun remuxToMpegTs(
        source: SeekableSource,
        output: OutputStream,
        shouldContinue: () -> Boolean = { true },
        onBytesWritten: (Long) -> Unit = {}
    ) {
        val parsed = parseMp4(source)
        if (parsed.isFragmented) {
            throw IOException("Fragmented MP4 (moof/mvex) cannot be directly remuxed to MPEG-TS.")
        }
        val videoTrack = parsed.videoTrack
            ?: throw IOException(
                "Unsupported video codec '${parsed.unsupportedVideoCodec ?: "unknown"}'. " +
                    "Only H.264 (avc1/avc3) can be remuxed to MPEG-TS."
            )
        val avcConfig = videoTrack.avcConfig
            ?: throw IOException("MP4 is missing H.264 avcC decoder configuration.")
        val audioTrack = parsed.audioTrack?.takeIf { it.aacConfig != null }

        val videoSamples = buildSampleLocations(videoTrack, isVideo = true)
        val audioSamples = if (audioTrack != null) buildSampleLocations(audioTrack, isVideo = false) else emptyList()

        val writer = TsPacketWriter(output, hasAudio = audioTrack != null, onBytesWritten = onBytesWritten)
        writer.writePatAndPmt()

        var vIdx = 0
        var aIdx = 0
        var lastPatPmtDts = Long.MIN_VALUE
        var writtenAny = false

        while ((vIdx < videoSamples.size || aIdx < audioSamples.size) && shouldContinue()) {
            val nextVideo = videoSamples.getOrNull(vIdx)
            val nextAudio = audioSamples.getOrNull(aIdx)

            val emitVideo = when {
                nextVideo == null -> false
                nextAudio == null -> true
                else -> nextVideo.dts90k <= nextAudio.dts90k
            }

            if (emitVideo && nextVideo != null) {
                if (nextVideo.isKeyframe || lastPatPmtDts == Long.MIN_VALUE || (nextVideo.dts90k - lastPatPmtDts) >= 36_000L) {
                    writer.writePatAndPmt()
                    lastPatPmtDts = nextVideo.dts90k
                }
                val raw = ByteArray(nextVideo.size)
                val read = source.readAt(nextVideo.offset, raw)
                if (read <= 0) break

                val annexB = convertLengthPrefixedToAnnexB(raw, read, avcConfig, includeSpsPps = nextVideo.isKeyframe)
                if (annexB.isNotEmpty()) {
                    writer.writePes(
                        pid = PID_VIDEO,
                        streamId = 0xE0,
                        payload = annexB,
                        pts90k = nextVideo.pts90k,
                        dts90k = if (nextVideo.pts90k != nextVideo.dts90k) nextVideo.dts90k else null,
                        pcr90k = if (nextVideo.isKeyframe || !writtenAny) nextVideo.dts90k else null,
                        randomAccess = nextVideo.isKeyframe
                    )
                    writtenAny = true
                }
                vIdx++
            } else if (nextAudio != null && audioTrack?.aacConfig != null) {
                val raw = ByteArray(nextAudio.size)
                val read = source.readAt(nextAudio.offset, raw)
                if (read <= 0) break

                val adtsFrame = wrapAacWithAdts(raw, read, audioTrack.aacConfig)
                writer.writePes(
                    pid = PID_AUDIO,
                    streamId = 0xC0,
                    payload = adtsFrame,
                    pts90k = nextAudio.pts90k,
                    dts90k = null,
                    pcr90k = null,
                    randomAccess = true
                )
                aIdx++
            }
        }
        writer.flush()
    }

    private fun parseMp4(source: SeekableSource): ParsedMp4 {
        val topBoxes = readChildBoxes(source, 0L, source.size)
        val moov = topBoxes.firstOrNull { it.type == "moov" }
            ?: throw IOException("MP4 missing 'moov' atom (file may be incomplete or invalid).")
        val moovChildren = readChildBoxes(source, moov.dataStart, moov.end)
        val isFragmented = moovChildren.any { it.type == "mvex" } || topBoxes.any { it.type == "moof" }

        var videoTrack: TrackInfo? = null
        var audioTrack: TrackInfo? = null
        var unsupportedVideoCodec: String? = null
        var unsupportedAudioCodec: String? = null

        for (trak in moovChildren.filter { it.type == "trak" }) {
            val mdia = findChildBox(source, trak.dataStart, trak.end, "mdia") ?: continue
            val mdhd = findChildBox(source, mdia.dataStart, mdia.end, "mdhd") ?: continue
            val hdlr = findChildBox(source, mdia.dataStart, mdia.end, "hdlr") ?: continue
            val minf = findChildBox(source, mdia.dataStart, mdia.end, "minf") ?: continue
            val stbl = findChildBox(source, minf.dataStart, minf.end, "stbl") ?: continue

            val handlerType = readHandlerType(source, hdlr)
            if (handlerType != "vide" && handlerType != "soun") continue

            val (timescale, duration) = readMdhd(source, mdhd)
            val stsd = findChildBox(source, stbl.dataStart, stbl.end, "stsd") ?: continue
            val stts = findChildBox(source, stbl.dataStart, stbl.end, "stts") ?: continue
            val stsc = findChildBox(source, stbl.dataStart, stbl.end, "stsc") ?: continue
            val stsz = findChildBox(source, stbl.dataStart, stbl.end, "stsz") ?: continue
            val stco = findChildBox(source, stbl.dataStart, stbl.end, "stco")
            val co64 = findChildBox(source, stbl.dataStart, stbl.end, "co64")
            val ctts = findChildBox(source, stbl.dataStart, stbl.end, "ctts")
            val stss = findChildBox(source, stbl.dataStart, stbl.end, "stss")

            val chunkOffsets = when {
                stco != null -> readStco(source, stco)
                co64 != null -> readCo64(source, co64)
                else -> LongArray(0)
            }
            val sampleSizes = readStsz(source, stsz)
            val stscEntries = readStsc(source, stsc)
            val sttsEntries = readStts(source, stts)
            val cttsEntries = if (ctts != null) readCtts(source, ctts) else emptyList()
            val syncSamples = if (stss != null) readStss(source, stss) else emptySet()

            val entryBox = readFirstStsdEntry(source, stsd) ?: continue
            if (handlerType == "vide" && videoTrack == null) {
                if (entryBox.type == "avc1" || entryBox.type == "avc3") {
                    val (w, h) = readVideoDimensions(source, entryBox)
                    val avcC = findChildBox(source, entryBox.dataStart + 78L, entryBox.end, "avcC")
                    val config = avcC?.let { parseAvcC(source, it) }
                    if (config != null) {
                        videoTrack = TrackInfo(
                            handlerType = "vide",
                            codecType = entryBox.type,
                            timescale = timescale,
                            duration = duration,
                            width = w,
                            height = h,
                            avcConfig = config,
                            sampleSizes = sampleSizes,
                            chunkOffsets = chunkOffsets,
                            stscEntries = stscEntries,
                            sttsEntries = sttsEntries,
                            cttsEntries = cttsEntries,
                            syncSamples = syncSamples
                        )
                    } else {
                        unsupportedVideoCodec = entryBox.type
                    }
                } else {
                    unsupportedVideoCodec = entryBox.type
                }
            } else if (handlerType == "soun" && audioTrack == null) {
                if (entryBox.type == "mp4a") {
                    val esds = findEsdsBox(source, entryBox)
                    val aacCfg = esds?.let { parseEsdsForAac(source, it) }
                    if (aacCfg != null) {
                        audioTrack = TrackInfo(
                            handlerType = "soun",
                            codecType = entryBox.type,
                            timescale = timescale,
                            duration = duration,
                            aacConfig = aacCfg,
                            sampleSizes = sampleSizes,
                            chunkOffsets = chunkOffsets,
                            stscEntries = stscEntries,
                            sttsEntries = sttsEntries,
                            cttsEntries = cttsEntries,
                            syncSamples = emptySet()
                        )
                    } else {
                        unsupportedAudioCodec = entryBox.type
                    }
                } else {
                    unsupportedAudioCodec = entryBox.type
                }
            }
        }

        return ParsedMp4(videoTrack, audioTrack, unsupportedVideoCodec, unsupportedAudioCodec, isFragmented)
    }

    private fun buildSampleLocations(track: TrackInfo, isVideo: Boolean): List<SampleLocation> {
        val total = track.sampleSizes.size
        if (total == 0 || track.chunkOffsets.isEmpty() || track.stscEntries.isEmpty() || track.timescale <= 0L) {
            return emptyList()
        }

        // Pre-expand offsets per sample using stsc + chunkOffsets + stsz
        val result = ArrayList<SampleLocation>(total)
        var sampleIdx = 0
        var stscIdx = 0

        // DTS & CTTS cursors
        var dtsTicks = 0L
        var sttsIdx = 0
        var sttsRemaining = track.sttsEntries.firstOrNull()?.count ?: 0

        var cttsIdx = 0
        var cttsRemaining = track.cttsEntries.firstOrNull()?.count ?: 0
        var cttsOffset = track.cttsEntries.firstOrNull()?.offset ?: 0

        for (chunkNum in 1..track.chunkOffsets.size) {
            if (sampleIdx >= total) break
            while (stscIdx + 1 < track.stscEntries.size &&
                chunkNum >= track.stscEntries[stscIdx + 1].firstChunk
            ) {
                stscIdx++
            }
            val samplesInChunk = track.stscEntries[stscIdx].samplesPerChunk
            var fileOffset = track.chunkOffsets[chunkNum - 1]

            repeat(samplesInChunk) {
                if (sampleIdx >= total) return@repeat
                val size = track.sampleSizes[sampleIdx]
                val dts90k = PTS_BASE_OFFSET + ((dtsTicks * 90_000L) / track.timescale)
                val ctsTicks = if (track.cttsEntries.isNotEmpty()) cttsOffset.toLong() else 0L
                val pts90k = (PTS_BASE_OFFSET + (((dtsTicks + ctsTicks) * 90_000L) / track.timescale))
                    .coerceAtLeast(dts90k)

                val isKey = if (isVideo) {
                    track.syncSamples.isEmpty() || track.syncSamples.contains(sampleIdx)
                } else {
                    true
                }

                result.add(
                    SampleLocation(
                        index = sampleIdx,
                        offset = fileOffset,
                        size = size,
                        dts90k = dts90k,
                        pts90k = pts90k,
                        isKeyframe = isKey
                    )
                )

                fileOffset += size
                sampleIdx++

                if (sttsIdx < track.sttsEntries.size) {
                    dtsTicks += track.sttsEntries[sttsIdx].delta.toLong()
                    sttsRemaining--
                    if (sttsRemaining <= 0) {
                        sttsIdx++
                        sttsRemaining = track.sttsEntries.getOrNull(sttsIdx)?.count ?: 0
                    }
                }

                if (cttsIdx < track.cttsEntries.size) {
                    cttsRemaining--
                    if (cttsRemaining <= 0) {
                        cttsIdx++
                        val next = track.cttsEntries.getOrNull(cttsIdx)
                        cttsRemaining = next?.count ?: 0
                        cttsOffset = next?.offset ?: 0
                    }
                }
            }
        }
        return result
    }

    private fun convertLengthPrefixedToAnnexB(
        sample: ByteArray,
        sampleLen: Int,
        avcConfig: AvcConfig,
        includeSpsPps: Boolean
    ): ByteArray {
        val out = ByteArrayOutputStream(sampleLen + 128)
        // H.264 Access Unit Delimiter (helps DVB/STB decoders synchronize frames)
        out.write(byteArrayOf(0x00, 0x00, 0x00, 0x01, 0x09, 0xF0.toByte()))

        if (includeSpsPps) {
            for (sps in avcConfig.spsList) {
                out.write(START_CODE)
                out.write(sps)
            }
            for (pps in avcConfig.ppsList) {
                out.write(START_CODE)
                out.write(pps)
            }
        }

        val lenSize = avcConfig.naluLengthSize
        var pos = 0
        while (pos + lenSize <= sampleLen) {
            var naluLen = 0
            for (i in 0 until lenSize) {
                naluLen = (naluLen shl 8) or (sample[pos + i].toInt() and 0xFF)
            }
            pos += lenSize
            if (naluLen <= 0 || pos + naluLen > sampleLen) break
            val nalType = sample[pos].toInt() and 0x1F
            // Skip duplicate AUD NALUs since we already emitted one at the start of the access unit
            if (nalType != 9) {
                out.write(START_CODE)
                out.write(sample, pos, naluLen)
            }
            pos += naluLen
        }
        return out.toByteArray()
    }

    private fun wrapAacWithAdts(frame: ByteArray, frameLen: Int, cfg: AacConfig): ByteArray {
        val totalLen = frameLen + 7
        val profile = (cfg.audioObjectType - 1).coerceIn(0, 3) // AAC-LC = 2 -> profile 1
        val freqIdx = cfg.sampleRateIndex.coerceIn(0, 12)
        val chanCfg = cfg.channelConfig.coerceIn(0, 7)

        val out = ByteArray(totalLen)
        out[0] = 0xFF.toByte()
        out[1] = 0xF1.toByte() // MPEG-4, Layer 0, no CRC
        out[2] = (((profile and 0x03) shl 6) or ((freqIdx and 0x0F) shl 2) or ((chanCfg shr 2) and 0x01)).toByte()
        out[3] = (((chanCfg and 0x03) shl 6) or ((totalLen shr 11) and 0x03)).toByte()
        out[4] = ((totalLen shr 3) and 0xFF).toByte()
        out[5] = (((totalLen and 0x07) shl 5) or 0x1F).toByte()
        out[6] = 0xFC.toByte()
        System.arraycopy(frame, 0, out, 7, frameLen)
        return out
    }

    private fun readChildBoxes(source: SeekableSource, start: Long, end: Long): List<Box> {
        val boxes = mutableListOf<Box>()
        val header = ByteArray(16)
        var pos = start
        while (pos + 8 <= end) {
            val read = source.readAt(pos, header, 0, 8)
            if (read < 8) break
            var size = readUInt32BE(header, 0)
            val type = String(header, 4, 4, Charsets.ISO_8859_1)
            var headerSize = 8L
            if (size == 1L) {
                if (pos + 16 > end) break
                source.readAt(pos + 8, header, 8, 8)
                size = readInt64BE(header, 8)
                headerSize = 16L
            } else if (size == 0L) {
                size = end - pos
            }
            if (size < headerSize || pos + size > end) break
            boxes.add(Box(type, pos, pos + headerSize, pos + size))
            pos += size
        }
        return boxes
    }

    private fun findChildBox(source: SeekableSource, start: Long, end: Long, type: String): Box? =
        readChildBoxes(source, start, end).firstOrNull { it.type == type }

    private fun readHandlerType(source: SeekableSource, hdlr: Box): String {
        val buf = ByteArray(12)
        if (source.readAt(hdlr.dataStart, buf) < 12) return ""
        return String(buf, 8, 4, Charsets.ISO_8859_1)
    }

    private fun readMdhd(source: SeekableSource, mdhd: Box): Pair<Long, Long> {
        val len = (mdhd.end - mdhd.dataStart).toInt().coerceAtMost(32)
        val buf = ByteArray(len)
        source.readAt(mdhd.dataStart, buf)
        val version = buf[0].toInt() and 0xFF
        return if (version == 1 && len >= 32) {
            val ts = readUInt32BE(buf, 20)
            val dur = readInt64BE(buf, 24)
            ts to dur
        } else if (len >= 20) {
            val ts = readUInt32BE(buf, 12)
            val dur = readUInt32BE(buf, 16)
            ts to dur
        } else {
            0L to 0L
        }
    }

    private fun readFirstStsdEntry(source: SeekableSource, stsd: Box): Box? {
        if (stsd.dataStart + 8 > stsd.end) return null
        return readChildBoxes(source, stsd.dataStart + 8L, stsd.end).firstOrNull()
    }

    private fun readVideoDimensions(source: SeekableSource, entry: Box): Pair<Int, Int> {
        val buf = ByteArray(36)
        if (source.readAt(entry.dataStart, buf) < 36) return 0 to 0
        val w = readUInt16BE(buf, 24)
        val h = readUInt16BE(buf, 26)
        return w to h
    }

    private fun parseAvcC(source: SeekableSource, avcC: Box): AvcConfig? {
        val len = (avcC.end - avcC.dataStart).toInt()
        if (len < 7 || len > 65536) return null
        val buf = ByteArray(len)
        source.readAt(avcC.dataStart, buf)
        var pos = 4
        val naluLengthSize = (buf[pos++].toInt() and 0x03) + 1
        val numSps = buf[pos++].toInt() and 0x1F
        val spsList = mutableListOf<ByteArray>()
        repeat(numSps) {
            if (pos + 2 > len) return null
            val spsLen = readUInt16BE(buf, pos)
            pos += 2
            if (pos + spsLen > len) return null
            spsList.add(buf.copyOfRange(pos, pos + spsLen))
            pos += spsLen
        }
        if (pos >= len) return null
        val numPps = buf[pos++].toInt() and 0xFF
        val ppsList = mutableListOf<ByteArray>()
        repeat(numPps) {
            if (pos + 2 > len) return null
            val ppsLen = readUInt16BE(buf, pos)
            pos += 2
            if (pos + ppsLen > len) return null
            ppsList.add(buf.copyOfRange(pos, pos + ppsLen))
            pos += ppsLen
        }
        if (spsList.isEmpty() || ppsList.isEmpty()) return null
        return AvcConfig(naluLengthSize, spsList, ppsList)
    }

    private fun findEsdsBox(source: SeekableSource, mp4aEntry: Box): Box? {
        val direct = findChildBox(source, mp4aEntry.dataStart + 28L, mp4aEntry.end, "esds")
        if (direct != null) return direct
        // QuickTime MOV files sometimes wrap esds inside wave box
        val wave = findChildBox(source, mp4aEntry.dataStart + 28L, mp4aEntry.end, "wave")
        if (wave != null) {
            return findChildBox(source, wave.dataStart, wave.end, "esds")
        }
        return null
    }

    private fun parseEsdsForAac(source: SeekableSource, esds: Box): AacConfig? {
        val len = (esds.end - esds.dataStart).toInt()
        if (len < 12 || len > 8192) return null
        val buf = ByteArray(len)
        source.readAt(esds.dataStart, buf)

        var pos = 4 // skip version + flags
        while (pos < len) {
            val tag = buf[pos++].toInt() and 0xFF
            val descLen = readDescriptorLength(buf, len) { pos++ }
            if (descLen < 0) return null
            if (tag == 0x03) { // ES_Descriptor
                if (pos + 3 > len) return null
                val flags = buf[pos + 2].toInt() and 0xFF
                pos += 3
                if ((flags and 0x80) != 0) pos += 2
                if ((flags and 0x40) != 0) {
                    if (pos >= len) return null
                    val urlLen = buf[pos].toInt() and 0xFF
                    pos += 1 + urlLen
                }
                if ((flags and 0x20) != 0) pos += 2
            } else if (tag == 0x04) { // DecoderConfigDescriptor
                if (pos + 13 > len) return null
                pos += 13
            } else if (tag == 0x05) { // DecoderSpecificInfo -> AudioSpecificConfig
                if (pos + 2 > len) return null
                val b0 = buf[pos].toInt() and 0xFF
                val b1 = buf[pos + 1].toInt() and 0xFF
                val objType = (b0 shr 3) and 0x1F
                val srIndex = ((b0 and 0x07) shl 1) or ((b1 shr 7) and 0x01)
                val chanCfg = (b1 shr 3) and 0x0F
                if (srIndex in AAC_SAMPLE_RATES.indices && chanCfg > 0) {
                    return AacConfig(
                        audioObjectType = objType.coerceAtLeast(2),
                        sampleRateIndex = srIndex,
                        channelConfig = chanCfg
                    )
                }
                return null
            } else {
                pos += descLen
            }
        }
        return null
    }

    private inline fun readDescriptorLength(buf: ByteArray, limit: Int, nextPos: () -> Int): Int {
        var value = 0
        repeat(4) {
            val idx = nextPos()
            if (idx >= limit) return -1
            val b = buf[idx].toInt() and 0xFF
            value = (value shl 7) or (b and 0x7F)
            if ((b and 0x80) == 0) return value
        }
        return value
    }

    private fun readStsz(source: SeekableSource, stsz: Box): IntArray {
        val hdr = ByteArray(12)
        if (source.readAt(stsz.dataStart, hdr) < 12) return IntArray(0)
        val uniformSize = readUInt32BE(hdr, 4).toInt()
        val count = readUInt32BE(hdr, 8).toInt().coerceAtLeast(0)
        if (uniformSize > 0) {
            return IntArray(count) { uniformSize }
        }
        val bytes = ByteArray(count * 4)
        source.readAt(stsz.dataStart + 12L, bytes)
        return IntArray(count) { i -> readUInt32BE(bytes, i * 4).toInt() }
    }

    private fun readStco(source: SeekableSource, stco: Box): LongArray {
        val hdr = ByteArray(8)
        if (source.readAt(stco.dataStart, hdr) < 8) return LongArray(0)
        val count = readUInt32BE(hdr, 4).toInt().coerceAtLeast(0)
        val bytes = ByteArray(count * 4)
        source.readAt(stco.dataStart + 8L, bytes)
        return LongArray(count) { i -> readUInt32BE(bytes, i * 4) }
    }

    private fun readCo64(source: SeekableSource, co64: Box): LongArray {
        val hdr = ByteArray(8)
        if (source.readAt(co64.dataStart, hdr) < 8) return LongArray(0)
        val count = readUInt32BE(hdr, 4).toInt().coerceAtLeast(0)
        val bytes = ByteArray(count * 8)
        source.readAt(co64.dataStart + 8L, bytes)
        return LongArray(count) { i -> readInt64BE(bytes, i * 8) }
    }

    private fun readStsc(source: SeekableSource, stsc: Box): List<StscEntry> {
        val hdr = ByteArray(8)
        if (source.readAt(stsc.dataStart, hdr) < 8) return emptyList()
        val count = readUInt32BE(hdr, 4).toInt().coerceAtLeast(0)
        val bytes = ByteArray(count * 12)
        source.readAt(stsc.dataStart + 8L, bytes)
        return List(count) { i ->
            StscEntry(
                firstChunk = readUInt32BE(bytes, i * 12).toInt(),
                samplesPerChunk = readUInt32BE(bytes, i * 12 + 4).toInt()
            )
        }
    }

    private fun readStts(source: SeekableSource, stts: Box): List<SttsEntry> {
        val hdr = ByteArray(8)
        if (source.readAt(stts.dataStart, hdr) < 8) return emptyList()
        val count = readUInt32BE(hdr, 4).toInt().coerceAtLeast(0)
        val bytes = ByteArray(count * 8)
        source.readAt(stts.dataStart + 8L, bytes)
        return List(count) { i ->
            SttsEntry(
                count = readUInt32BE(bytes, i * 8).toInt(),
                delta = readUInt32BE(bytes, i * 8 + 4).toInt()
            )
        }
    }

    private fun readCtts(source: SeekableSource, ctts: Box): List<CttsEntry> {
        val hdr = ByteArray(8)
        if (source.readAt(ctts.dataStart, hdr) < 8) return emptyList()
        val count = readUInt32BE(hdr, 4).toInt().coerceAtLeast(0)
        val bytes = ByteArray(count * 8)
        source.readAt(ctts.dataStart + 8L, bytes)
        return List(count) { i ->
            CttsEntry(
                count = readUInt32BE(bytes, i * 8).toInt(),
                offset = readInt32BE(bytes, i * 8 + 4)
            )
        }
    }

    private fun readStss(source: SeekableSource, stss: Box): Set<Int> {
        val hdr = ByteArray(8)
        if (source.readAt(stss.dataStart, hdr) < 8) return emptySet()
        val count = readUInt32BE(hdr, 4).toInt().coerceAtLeast(0)
        val bytes = ByteArray(count * 4)
        source.readAt(stss.dataStart + 8L, bytes)
        val set = HashSet<Int>(count)
        for (i in 0 until count) {
            val oneBased = readUInt32BE(bytes, i * 4).toInt()
            if (oneBased >= 1) set.add(oneBased - 1)
        }
        return set
    }

    private fun readUInt16BE(b: ByteArray, off: Int): Int =
        ((b[off].toInt() and 0xFF) shl 8) or (b[off + 1].toInt() and 0xFF)

    private fun readInt32BE(b: ByteArray, off: Int): Int =
        ((b[off].toInt() and 0xFF) shl 24) or
            ((b[off + 1].toInt() and 0xFF) shl 16) or
            ((b[off + 2].toInt() and 0xFF) shl 8) or
            (b[off + 3].toInt() and 0xFF)

    private fun readUInt32BE(b: ByteArray, off: Int): Long =
        readInt32BE(b, off).toLong() and 0xFFFFFFFFL

    private fun readInt64BE(b: ByteArray, off: Int): Long =
        (readUInt32BE(b, off) shl 32) or readUInt32BE(b, off + 4)

    private val START_CODE = byteArrayOf(0x00, 0x00, 0x00, 0x01)

    /**
     * Writes valid 188-byte MPEG-TS packets (PAT, PMT, and PES video/audio packets with PCR).
     */
    private class TsPacketWriter(
        private val output: OutputStream,
        private val hasAudio: Boolean,
        private val onBytesWritten: (Long) -> Unit
    ) {
        private val ccByPid = IntArray(8192)
        private val batchBuf = ByteArray(188 * 32)
        private var batchPos = 0
        private val packet = ByteArray(188)

        private fun nextCc(pid: Int): Int {
            val cc = ccByPid[pid] and 0x0F
            ccByPid[pid] = (cc + 1) and 0x0F
            return cc
        }

        private fun emitPacket() {
            if (batchPos + 188 > batchBuf.size) {
                flush()
            }
            System.arraycopy(packet, 0, batchBuf, batchPos, 188)
            batchPos += 188
        }

        fun flush() {
            if (batchPos > 0) {
                output.write(batchBuf, 0, batchPos)
                output.flush()
                onBytesWritten(batchPos.toLong())
                batchPos = 0
            }
        }

        fun writePatAndPmt() {
            // PAT (Program 1 -> PMT PID 0x1000)
            val patSection = byteArrayOf(
                0x00, // table_id
                0xB0.toByte(), 0x0D, // section_syntax_indicator + length (13)
                0x00, 0x01, // transport_stream_id
                0xC1.toByte(), // version 0, current_next=1
                0x00, 0x00, // section_number, last_section_number
                0x00, 0x01, // program_number = 1
                0xF0.toByte(), 0x00 // PMT PID = 0x1000 (upper 3 bits reserved = 111)
            )
            writePsiPacket(PID_PAT, patSection)

            // PMT (Video PID 0x0100 H.264, optional Audio PID 0x0101 ADTS AAC)
            val streams = ByteArrayOutputStream()
            // H.264 video
            streams.write(STREAM_TYPE_H264)
            streams.write(0xE0 or ((PID_VIDEO shr 8) and 0x1F))
            streams.write(PID_VIDEO and 0xFF)
            streams.write(0xF0)
            streams.write(0x00)
            if (hasAudio) {
                streams.write(STREAM_TYPE_AAC_ADTS)
                streams.write(0xE0 or ((PID_AUDIO shr 8) and 0x1F))
                streams.write(PID_AUDIO and 0xFF)
                streams.write(0xF0)
                streams.write(0x00)
            }
            val streamBytes = streams.toByteArray()
            val sectionLen = 9 + streamBytes.size + 4 // 5 header after length + 4 program info len + streams + CRC
            val pmtSection = ByteArray(3 + 5 + 4 + streamBytes.size)
            pmtSection[0] = 0x02 // table_id
            pmtSection[1] = (0xB0 or ((sectionLen shr 8) and 0x0F)).toByte()
            pmtSection[2] = (sectionLen and 0xFF).toByte()
            pmtSection[3] = 0x00 // program_number
            pmtSection[4] = 0x01
            pmtSection[5] = 0xC1.toByte() // version 0, current_next=1
            pmtSection[6] = 0x00 // section_number
            pmtSection[7] = 0x00 // last_section_number
            pmtSection[8] = (0xE0 or ((PID_VIDEO shr 8) and 0x1F)).toByte() // PCR_PID = video
            pmtSection[9] = (PID_VIDEO and 0xFF).toByte()
            pmtSection[10] = 0xF0.toByte() // program_info_length = 0
            pmtSection[11] = 0x00
            System.arraycopy(streamBytes, 0, pmtSection, 12, streamBytes.size)
            writePsiPacket(PID_PMT, pmtSection)
        }

        private fun writePsiPacket(pid: Int, sectionWithoutCrc: ByteArray) {
            packet.fill(0xFF.toByte())
            packet[0] = MpegTsAnalyzer.SYNC_BYTE
            packet[1] = (0x40 or ((pid shr 8) and 0x1F)).toByte() // PUSI = 1
            packet[2] = (pid and 0xFF).toByte()
            packet[3] = (0x10 or nextCc(pid)).toByte() // payload only
            packet[4] = 0x00 // pointer_field
            System.arraycopy(sectionWithoutCrc, 0, packet, 5, sectionWithoutCrc.size)
            val crc = MpegTsAnalyzer.crc32Mpeg2(sectionWithoutCrc, 0, sectionWithoutCrc.size)
            val crcPos = 5 + sectionWithoutCrc.size
            packet[crcPos] = ((crc ushr 24) and 0xFF).toByte()
            packet[crcPos + 1] = ((crc ushr 16) and 0xFF).toByte()
            packet[crcPos + 2] = ((crc ushr 8) and 0xFF).toByte()
            packet[crcPos + 3] = (crc and 0xFF).toByte()
            emitPacket()
        }

        fun writePes(
            pid: Int,
            streamId: Int,
            payload: ByteArray,
            pts90k: Long,
            dts90k: Long?,
            pcr90k: Long?,
            randomAccess: Boolean
        ) {
            val ptsDtsFlags = if (dts90k != null) 0xC0 else 0x80
            val optionalHeaderLen = if (dts90k != null) 10 else 5
            val totalPesBody = 3 + optionalHeaderLen + payload.size
            val pesLengthField = if (totalPesBody <= 0xFFFF && streamId != 0xE0) totalPesBody else 0

            val pesHeader = ByteArray(9 + optionalHeaderLen)
            pesHeader[0] = 0x00
            pesHeader[1] = 0x00
            pesHeader[2] = 0x01
            pesHeader[3] = streamId.toByte()
            pesHeader[4] = ((pesLengthField shr 8) and 0xFF).toByte()
            pesHeader[5] = (pesLengthField and 0xFF).toByte()
            pesHeader[6] = 0x80.toByte()
            pesHeader[7] = ptsDtsFlags.toByte()
            pesHeader[8] = optionalHeaderLen.toByte()
            val ptsBytes = MpegTsAnalyzer.encodePtsDts(pts90k, if (dts90k != null) 0x30 else 0x20)
            System.arraycopy(ptsBytes, 0, pesHeader, 9, 5)
            if (dts90k != null) {
                val dtsBytes = MpegTsAnalyzer.encodePtsDts(dts90k, 0x10)
                System.arraycopy(dtsBytes, 0, pesHeader, 14, 5)
            }

            val totalLen = pesHeader.size + payload.size
            var offset = 0
            var first = true

            while (offset < totalLen) {
                val remaining = totalLen - offset
                val includePcr = first && pcr90k != null
                val includeRandomAccess = first && randomAccess
                var adaptationLen = 0
                var hasAdaptation = false

                if (includePcr) {
                    hasAdaptation = true
                    adaptationLen = 7 // 1 flags + 6 PCR
                } else if (includeRandomAccess) {
                    hasAdaptation = true
                    adaptationLen = 1 // 1 flags
                }

                val maxPayload = 184 - if (hasAdaptation) (1 + adaptationLen) else 0
                val payloadToWrite: Int
                if (remaining < maxPayload) {
                    hasAdaptation = true
                    val neededStuffing = maxPayload - remaining
                    adaptationLen = if (adaptationLen == 0) {
                        (neededStuffing - 1).coerceAtLeast(0)
                    } else {
                        adaptationLen + neededStuffing
                    }
                    payloadToWrite = remaining
                } else {
                    payloadToWrite = maxPayload
                }

                packet.fill(0xFF.toByte())
                packet[0] = MpegTsAnalyzer.SYNC_BYTE
                packet[1] = ((if (first) 0x40 else 0x00) or ((pid shr 8) and 0x1F)).toByte()
                packet[2] = (pid and 0xFF).toByte()
                packet[3] = ((if (hasAdaptation) 0x30 else 0x10) or nextCc(pid)).toByte()

                var p = 4
                if (hasAdaptation) {
                    packet[p++] = adaptationLen.toByte()
                    if (adaptationLen > 0) {
                        var flags = 0
                        if (includeRandomAccess) flags = flags or 0x40
                        if (includePcr) flags = flags or 0x10
                        packet[p++] = flags.toByte()
                        if (includePcr && pcr90k != null) {
                            val pcrBytes = MpegTsAnalyzer.encodePcr(pcr90k)
                            System.arraycopy(pcrBytes, 0, packet, p, 6)
                            p += 6
                        }
                    }
                    p = 4 + 1 + adaptationLen
                }

                // Copy from virtual [pesHeader + payload] starting at offset
                var copied = 0
                while (copied < payloadToWrite) {
                    val curOff = offset + copied
                    if (curOff < pesHeader.size) {
                        val take = (pesHeader.size - curOff).coerceAtMost(payloadToWrite - copied)
                        System.arraycopy(pesHeader, curOff, packet, p + copied, take)
                        copied += take
                    } else {
                        val pOff = curOff - pesHeader.size
                        val take = (payload.size - pOff).coerceAtMost(payloadToWrite - copied)
                        System.arraycopy(payload, pOff, packet, p + copied, take)
                        copied += take
                    }
                }

                emitPacket()
                offset += payloadToWrite
                first = false
            }
        }
    }
}
