package com.forevercast.app.streaming

import com.forevercast.app.model.ContainerFormat
import java.io.InputStream
import java.io.OutputStream

/**
 * Utilities for analyzing, validating, aligning, and packetizing MPEG Transport Stream (MPEG-TS).
 */
object MpegTsAnalyzer {

    const val PACKET_SIZE = 188
    const val SYNC_BYTE: Byte = 0x47
    const val MIME_MPEG_TS = "video/mp2t"

    /**
     * Searches [data] (up to [length]) for a verified 188-byte MPEG-TS sync offset.
     * Requires at least [requiredConsecutive] packets spaced exactly 188 bytes apart
     * to avoid false positives on arbitrary binary data containing 0x47.
     */
    fun findSyncOffset(
        data: ByteArray,
        length: Int = data.size,
        requiredConsecutive: Int = 3
    ): Int {
        if (length < PACKET_SIZE) return -1
        val maxChecks = when {
            length >= PACKET_SIZE * requiredConsecutive -> requiredConsecutive
            length >= PACKET_SIZE * 2 -> 2
            else -> 1
        }
        val limit = (length - (maxChecks - 1) * PACKET_SIZE - 1).coerceAtLeast(0)
        for (offset in 0..limit) {
            if (data[offset] != SYNC_BYTE) continue
            var matched = true
            for (k in 1 until maxChecks) {
                val pos = offset + k * PACKET_SIZE
                if (pos >= length || data[pos] != SYNC_BYTE) {
                    matched = false
                    break
                }
            }
            if (matched) return offset
        }
        return -1
    }

    fun isMpegTs(data: ByteArray, length: Int = data.size): Boolean {
        if (length < PACKET_SIZE * 2) return false
        return findSyncOffset(data, length, requiredConsecutive = 3) >= 0
    }

    /**
     * Detects container format from URL/filename, HTTP/SAF content type, and optional leading bytes.
     */
    fun detectContainerFormat(
        nameOrUrl: String,
        contentType: String? = null,
        headerBytes: ByteArray? = null,
        headerLength: Int = headerBytes?.size ?: 0
    ): ContainerFormat {
        val cleanPath = nameOrUrl.lowercase().substringBefore('?').substringBefore('#')
        val cleanMime = contentType?.lowercase()?.substringBefore(';')?.trim().orEmpty()

        // 1) Inspect header bytes first when available — most reliable signal!
        if (headerBytes != null && headerLength > 0) {
            val headText = String(headerBytes, 0, headerLength.coerceAtMost(64), Charsets.US_ASCII)
            if (headText.trimStart().startsWith("#EXTM3U")) {
                return ContainerFormat.HLS_PLAYLIST
            }
            if (isMpegTs(headerBytes, headerLength)) {
                return ContainerFormat.MPEG_TS
            }
            if (headerLength >= 12) {
                val boxType = String(headerBytes, 4, 4, Charsets.US_ASCII)
                if (boxType == "ftyp" || boxType == "moov" || boxType == "mdat") {
                    return ContainerFormat.MP4
                }
                // EBML magic (MKV / WebM)
                if (headerBytes[0] == 0x1A.toByte() && headerBytes[1] == 0x45.toByte() &&
                    headerBytes[2] == 0xDF.toByte() && headerBytes[3] == 0xA3.toByte()
                ) {
                    return ContainerFormat.MKV_WEBM
                }
                // RIFF .... AVI
                if (String(headerBytes, 0, 4, Charsets.US_ASCII) == "RIFF" &&
                    String(headerBytes, 8, 4, Charsets.US_ASCII) == "AVI "
                ) {
                    return ContainerFormat.AVI
                }
                // FLV
                if (String(headerBytes, 0, 3, Charsets.US_ASCII) == "FLV") {
                    return ContainerFormat.FLV
                }
            }
        }

        // 2) MIME type check
        when {
            cleanMime == "video/mp2t" ||
                cleanMime == "video/vnd.dlna.mpeg-tts" ||
                cleanMime == "video/mpeg" ||
                cleanMime == "application/mp2t" -> return ContainerFormat.MPEG_TS
            cleanMime == "application/vnd.apple.mpegurl" ||
                cleanMime == "application/x-mpegurl" ||
                cleanMime == "audio/mpegurl" ||
                cleanMime == "audio/x-mpegurl" -> return ContainerFormat.HLS_PLAYLIST
            cleanMime == "video/mp4" ||
                cleanMime == "video/quicktime" ||
                cleanMime == "video/x-m4v" -> return ContainerFormat.MP4
            cleanMime == "video/x-matroska" ||
                cleanMime == "video/webm" -> return ContainerFormat.MKV_WEBM
            cleanMime == "video/x-msvideo" ||
                cleanMime == "video/avi" -> return ContainerFormat.AVI
            cleanMime == "video/x-flv" -> return ContainerFormat.FLV
        }

        // 3) Extension fallback
        return when {
            cleanPath.endsWith(".ts") ||
                cleanPath.endsWith(".m2ts") ||
                cleanPath.endsWith(".mts") ||
                cleanPath.endsWith(".mpg") ||
                cleanPath.endsWith(".mpeg") -> ContainerFormat.MPEG_TS
            cleanPath.endsWith(".m3u8") ||
                cleanPath.endsWith(".m3u") -> ContainerFormat.HLS_PLAYLIST
            cleanPath.endsWith(".mp4") ||
                cleanPath.endsWith(".m4v") ||
                cleanPath.endsWith(".mov") -> ContainerFormat.MP4
            cleanPath.endsWith(".mkv") ||
                cleanPath.endsWith(".webm") -> ContainerFormat.MKV_WEBM
            cleanPath.endsWith(".avi") -> ContainerFormat.AVI
            cleanPath.endsWith(".flv") -> ContainerFormat.FLV
            else -> ContainerFormat.UNKNOWN
        }
    }

    /**
     * Copies an MPEG-TS segment from [input] to [output], skipping any leading non-TS bytes
     * (such as ID3 metadata tags commonly embedded in HLS segments) and emitting only complete
     * 188-byte aligned packets starting with 0x47.
     *
     * Returns the number of TS bytes written.
     */
    fun copyAlignedTsPackets(
        input: InputStream,
        output: OutputStream,
        shouldContinue: () -> Boolean = { true }
    ): Long {
        val probe = ByteArray(16 * 1024)
        var probeFilled = 0
        // Read enough bytes to verify sync past any ID3 tag prefix (up to ~16KB)
        while (probeFilled < probe.size) {
            val want = probe.size - probeFilled
            val read = input.read(probe, probeFilled, want)
            if (read <= 0) break
            probeFilled += read
            if (probeFilled >= PACKET_SIZE * 4 && findSyncOffset(probe, probeFilled) >= 0) {
                break
            }
        }
        if (probeFilled == 0) return 0L

        // If the segment begins with an ID3v2 tag, skip it cleanly before probing sync
        var startSearch = 0
        if (probeFilled >= 10 &&
            probe[0] == 'I'.code.toByte() &&
            probe[1] == 'D'.code.toByte() &&
            probe[2] == '3'.code.toByte()
        ) {
            val tagSize = ((probe[6].toInt() and 0x7F) shl 21) or
                ((probe[7].toInt() and 0x7F) shl 14) or
                ((probe[8].toInt() and 0x7F) shl 7) or
                (probe[9].toInt() and 0x7F)
            val endOfTag = 10 + tagSize
            if (endOfTag < probeFilled) {
                startSearch = endOfTag
            } else {
                // Skip remaining ID3 bytes from stream
                var toSkip = (endOfTag - probeFilled).toLong()
                while (toSkip > 0) {
                    val skipped = input.skip(toSkip)
                    if (skipped <= 0) {
                        val b = input.read()
                        if (b < 0) return 0L
                        toSkip--
                    } else {
                        toSkip -= skipped
                    }
                }
                probeFilled = input.read(probe, 0, probe.size).coerceAtLeast(0)
                startSearch = 0
            }
        }

        val syncSlice = if (startSearch > 0) {
            probe.copyOfRange(startSearch, probeFilled)
        } else {
            probe
        }
        val sliceLen = if (startSearch > 0) probeFilled - startSearch else probeFilled
        val syncOffset = findSyncOffset(syncSlice, sliceLen)
        if (syncOffset < 0) {
            return -1L // Not a valid MPEG-TS segment!
        }

        val buffer = ByteArray(32 * PACKET_SIZE) // 6016 bytes
        var pendingLen = 0
        var written = 0L

        val initialAvail = sliceLen - syncOffset
        var pos = syncOffset
        while (pos < sliceLen && shouldContinue()) {
            val copy = (buffer.size - pendingLen).coerceAtMost(sliceLen - pos)
            System.arraycopy(syncSlice, pos, buffer, pendingLen, copy)
            pendingLen += copy
            pos += copy

            val fullPacketsLen = (pendingLen / PACKET_SIZE) * PACKET_SIZE
            if (fullPacketsLen > 0) {
                output.write(buffer, 0, fullPacketsLen)
                written += fullPacketsLen
                val rem = pendingLen - fullPacketsLen
                if (rem > 0) {
                    System.arraycopy(buffer, fullPacketsLen, buffer, 0, rem)
                }
                pendingLen = rem
            }
        }

        if (initialAvail >= 0) {
            while (shouldContinue()) {
                val read = input.read(buffer, pendingLen, buffer.size - pendingLen)
                if (read <= 0) break
                pendingLen += read

                // Verify we are still aligned; re-sync if a corrupt segment introduces stray bytes
                if (pendingLen >= PACKET_SIZE && buffer[0] != SYNC_BYTE) {
                    val resync = findSyncOffset(buffer, pendingLen, requiredConsecutive = 2)
                    if (resync < 0) {
                        pendingLen = 0
                        continue
                    }
                    if (resync > 0) {
                        System.arraycopy(buffer, resync, buffer, 0, pendingLen - resync)
                        pendingLen -= resync
                    }
                }

                val fullPacketsLen = (pendingLen / PACKET_SIZE) * PACKET_SIZE
                if (fullPacketsLen > 0) {
                    output.write(buffer, 0, fullPacketsLen)
                    written += fullPacketsLen
                    val rem = pendingLen - fullPacketsLen
                    if (rem > 0) {
                        System.arraycopy(buffer, fullPacketsLen, buffer, 0, rem)
                    }
                    pendingLen = rem
                }
            }
        }
        output.flush()
        return written
    }

    /**
     * Standard MPEG-2 CRC-32 (polynomial 0x04C11DB7, init 0xFFFFFFFF, no reflection, no final XOR)
     * required at the end of PAT and PMT tables.
     */
    fun crc32Mpeg2(data: ByteArray, offset: Int, length: Int): Int {
        var crc = 0xFFFFFFFF.toInt()
        for (i in offset until (offset + length)) {
            crc = crc xor ((data[i].toInt() and 0xFF) shl 24)
            repeat(8) {
                crc = if ((crc and 0x80000000.toInt()) != 0) {
                    (crc shl 1) xor 0x04C11DB7
                } else {
                    crc shl 1
                }
            }
        }
        return crc
    }

    /**
     * Encodes a 33-bit 90kHz PTS or DTS timestamp into 5 PES header bytes.
     * [prefix] should be 0x20 (PTS only), 0x30 (PTS with DTS following), or 0x10 (DTS).
     */
    fun encodePtsDts(value90k: Long, prefix: Int): ByteArray {
        val v = value90k and 0x1FFFFFFFFL
        return byteArrayOf(
            ((prefix and 0xF0) or (((v ushr 30) and 0x07L).toInt() shl 1) or 0x01).toByte(),
            ((v ushr 22) and 0xFFL).toByte(),
            ((((v ushr 15) and 0x7FL).toInt() shl 1) or 0x01).toByte(),
            ((v ushr 7) and 0xFFL).toByte(),
            ((((v and 0x7FL).toInt() shl 1) or 0x01)).toByte()
        )
    }

    /**
     * Encodes a 6-byte MPEG-TS PCR adaptation field value from a 90kHz base tick.
     */
    fun encodePcr(base90k: Long, extension: Int = 0): ByteArray {
        val b = base90k and 0x1FFFFFFFFL
        val e = extension and 0x1FF
        return byteArrayOf(
            ((b ushr 25) and 0xFFL).toByte(),
            ((b ushr 17) and 0xFFL).toByte(),
            ((b ushr 9) and 0xFFL).toByte(),
            ((b ushr 1) and 0xFFL).toByte(),
            ((((b and 0x01L).toInt() shl 7) or 0x7E or ((e ushr 8) and 0x01))).toByte(),
            (e and 0xFF).toByte()
        )
    }
}
