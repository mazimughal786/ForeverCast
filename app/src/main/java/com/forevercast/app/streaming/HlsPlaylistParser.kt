package com.forevercast.app.streaming

import com.forevercast.app.model.HlsInspectionResult
import com.forevercast.app.model.HlsMediaPlaylist
import com.forevercast.app.model.HlsSegment
import com.forevercast.app.model.HlsVariant
import java.net.URI

/**
 * Pure JVM parser for HLS Master and Media playlists (.m3u8).
 *
 * Detects DRM/encrypted streams, fMP4 (#EXT-X-MAP / .m4s), and H.264/AAC codec compatibility
 * before any streaming attempt so unsupported formats report clear, honest errors.
 */
object HlsPlaylistParser {

    private val ATTRIBUTE_REGEX = Regex("""([A-Z0-9-]+)=("([^"]*)"|[^,]*)""")

    fun parse(content: String, playlistUrl: String): HlsInspectionResult {
        val lines = content.removePrefix("\uFEFF")
            .lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .toList()

        if (lines.isEmpty() || !lines.first().startsWith("#EXTM3U")) {
            return HlsInspectionResult.Unsupported(
                "Invalid HLS playlist: missing #EXTM3U header."
            )
        }

        val isMaster = lines.any { it.startsWith("#EXT-X-STREAM-INF") }
        return if (isMaster) {
            parseMasterPlaylist(lines, playlistUrl)
        } else {
            parseMediaPlaylist(lines, playlistUrl)
        }
    }

    private fun parseMasterPlaylist(lines: List<String>, baseUrl: String): HlsInspectionResult {
        val variants = mutableListOf<HlsVariant>()
        var i = 0
        while (i < lines.size) {
            val line = lines[i]
            if (line.startsWith("#EXT-X-STREAM-INF:")) {
                val attrs = parseAttributes(line.substringAfter("#EXT-X-STREAM-INF:"))
                // Find the next non-comment URI line
                var j = i + 1
                while (j < lines.size && lines[j].startsWith("#")) j++
                if (j < lines.size) {
                    val uri = resolveUrl(baseUrl, lines[j])
                    val bandwidth = attrs["BANDWIDTH"]?.toLongOrNull()
                        ?: attrs["AVERAGE-BANDWIDTH"]?.toLongOrNull()
                        ?: 0L
                    val resolution = attrs["RESOLUTION"]?.split('x', 'X')
                    val width = resolution?.getOrNull(0)?.toIntOrNull()
                    val height = resolution?.getOrNull(1)?.toIntOrNull()
                    val codecs = attrs["CODECS"].orEmpty()
                    val frameRate = attrs["FRAME-RATE"]?.toDoubleOrNull()

                    val (vCompat, aCompat, note) = evaluateCodecs(codecs)
                    variants.add(
                        HlsVariant(
                            url = uri,
                            bandwidthBps = bandwidth,
                            width = width,
                            height = height,
                            codecs = codecs,
                            frameRate = frameRate,
                            videoCompatible = vCompat,
                            audioCompatible = aCompat,
                            compatibilityNote = note
                        )
                    )
                    i = j
                }
            }
            i++
        }

        if (variants.isEmpty()) {
            return HlsInspectionResult.Unsupported(
                "HLS master playlist contains no playable stream variants."
            )
        }

        // Prefer fully compatible H.264/AAC variants first, then highest resolution/bitrate
        val sorted = variants.sortedWith(
            compareByDescending<HlsVariant> { it.isFullyCompatible }
                .thenByDescending { it.height ?: 0 }
                .thenByDescending { it.bandwidthBps }
        )
        return HlsInspectionResult.Master(url = baseUrl, variants = sorted)
    }

    private fun parseMediaPlaylist(lines: List<String>, baseUrl: String): HlsInspectionResult {
        var targetDuration = 6
        var mediaSequence = 0L
        var isEndList = false
        var currentEncryptionMethod: String? = null
        var hasEncryptedSegments = false
        var hasInitMap = false
        var pendingDiscontinuity = false
        var hasAnyDiscontinuity = false
        var pendingDuration = 0.0
        var pendingByteRangeLen: Long? = null
        var pendingByteRangeOffset: Long? = null
        var lastByteRangeEnd = 0L
        val segments = mutableListOf<HlsSegment>()
        var nextSeq = 0L

        for (line in lines) {
            when {
                line.startsWith("#EXT-X-TARGETDURATION:") -> {
                    targetDuration = line.substringAfter(':').trim().toDoubleOrNull()?.toInt()?.coerceAtLeast(1) ?: 6
                }
                line.startsWith("#EXT-X-MEDIA-SEQUENCE:") -> {
                    mediaSequence = line.substringAfter(':').trim().toLongOrNull() ?: 0L
                    nextSeq = mediaSequence
                }
                line == "#EXT-X-ENDLIST" -> {
                    isEndList = true
                }
                line.startsWith("#EXT-X-KEY:") -> {
                    val attrs = parseAttributes(line.substringAfter("#EXT-X-KEY:"))
                    val method = attrs["METHOD"]?.uppercase()?.trim()
                    currentEncryptionMethod = method
                    if (method != null && method != "NONE") {
                        hasEncryptedSegments = true
                    }
                }
                line.startsWith("#EXT-X-MAP:") -> {
                    hasInitMap = true
                }
                line == "#EXT-X-DISCONTINUITY" -> {
                    pendingDiscontinuity = true
                    hasAnyDiscontinuity = true
                }
                line.startsWith("#EXTINF:") -> {
                    pendingDuration = line.substringAfter(':')
                        .substringBefore(',')
                        .trim()
                        .toDoubleOrNull() ?: 0.0
                }
                line.startsWith("#EXT-X-BYTERANGE:") -> {
                    val spec = line.substringAfter(':').trim()
                    val len = spec.substringBefore('@').toLongOrNull()
                    val offset = if (spec.contains('@')) {
                        spec.substringAfter('@').toLongOrNull()
                    } else {
                        lastByteRangeEnd
                    }
                    pendingByteRangeLen = len
                    pendingByteRangeOffset = offset
                    if (len != null && offset != null) {
                        lastByteRangeEnd = offset + len
                    }
                }
                line.startsWith("#") -> {
                    // Ignore other tags safely
                }
                else -> {
                    val resolvedUrl = resolveUrl(baseUrl, line)
                    segments.add(
                        HlsSegment(
                            sequence = nextSeq++,
                            url = resolvedUrl,
                            durationSec = pendingDuration,
                            discontinuity = pendingDiscontinuity,
                            byteRangeLength = pendingByteRangeLen,
                            byteRangeOffset = pendingByteRangeOffset
                        )
                    )
                    pendingDuration = 0.0
                    pendingDiscontinuity = false
                    pendingByteRangeLen = null
                    pendingByteRangeOffset = null
                }
            }
        }

        if (hasEncryptedSegments) {
            val methodLabel = currentEncryptionMethod ?: "DRM/Encryption"
            return HlsInspectionResult.Unsupported(
                "This HLS stream is encrypted ($methodLabel). ForeverCast does not bypass DRM or encrypted streams."
            )
        }

        if (hasInitMap) {
            return HlsInspectionResult.Unsupported(
                "This HLS stream uses fragmented MP4 (fMP4 / CMAF via #EXT-X-MAP). " +
                    "Only unencrypted MPEG-TS segment HLS streams can be directly remuxed to continuous MPEG-TS."
            )
        }

        if (segments.isEmpty()) {
            return HlsInspectionResult.Unsupported(
                "HLS media playlist contains no video segments."
            )
        }

        // Check obvious non-TS segment extensions (allow query params or extensionless CDN URLs,
        // which are verified via 0x47 sync bytes at runtime)
        val firstPath = segments.first().url.lowercase().substringBefore('?').substringBefore('#')
        if (firstPath.endsWith(".m4s") || firstPath.endsWith(".mp4") || firstPath.endsWith(".cmfv")) {
            return HlsInspectionResult.Unsupported(
                "HLS segments are fMP4 (${firstPath.substringAfterLast('.')}), not MPEG-TS (.ts). " +
                    "Forever Premium X requires MPEG-TS streams."
            )
        }

        val playlist = HlsMediaPlaylist(
            url = baseUrl,
            targetDurationSec = targetDuration,
            mediaSequence = mediaSequence,
            isEndList = isEndList,
            segments = segments,
            encryptionMethod = currentEncryptionMethod,
            hasInitMap = false,
            hasDiscontinuity = hasAnyDiscontinuity
        )
        return HlsInspectionResult.Media(playlist)
    }

    internal fun evaluateCodecs(codecsAttr: String): Triple<Boolean, Boolean, String?> {
        if (codecsAttr.isBlank()) return Triple(true, true, null)
        val tokens = codecsAttr.lowercase().split(',').map { it.trim() }.filter { it.isNotEmpty() }
        var videoOk = true
        var audioOk = true
        val warnings = mutableListOf<String>()

        for (codec in tokens) {
            when {
                codec.startsWith("avc1") || codec.startsWith("avc3") -> videoOk = true
                codec.startsWith("hev1") || codec.startsWith("hvc1") -> {
                    videoOk = false
                    warnings.add("HEVC/H.265 may not decode on receiver")
                }
                codec.startsWith("vp09") || codec.startsWith("vp8") -> {
                    videoOk = false
                    warnings.add("VP8/VP9 is not compatible with MPEG-TS receivers")
                }
                codec.startsWith("av01") -> {
                    videoOk = false
                    warnings.add("AV1 is not compatible with MPEG-TS receivers")
                }
                codec.startsWith("mp4a") -> audioOk = true
                codec.startsWith("opus") -> {
                    audioOk = false
                    warnings.add("Opus audio is not supported by receiver")
                }
                codec.startsWith("ec-3") || codec.startsWith("ac-3") -> {
                    warnings.add("Dolby audio ($codec) detected; AAC is preferred")
                }
            }
        }
        return Triple(videoOk, audioOk, warnings.takeIf { it.isNotEmpty() }?.joinToString("; "))
    }

    internal fun parseAttributes(attrString: String): Map<String, String> {
        val result = mutableMapOf<String, String>()
        for (match in ATTRIBUTE_REGEX.findAll(attrString)) {
            val key = match.groupValues[1].uppercase()
            val rawValue = match.groupValues[2]
            val unquoted = if (rawValue.startsWith('"') && rawValue.endsWith('"') && rawValue.length >= 2) {
                rawValue.substring(1, rawValue.length - 1)
            } else {
                rawValue
            }
            result[key] = unquoted
        }
        return result
    }

    internal fun resolveUrl(baseUrl: String, entry: String): String {
        val trimmed = entry.trim()
        if (trimmed.startsWith("http://", ignoreCase = true) ||
            trimmed.startsWith("https://", ignoreCase = true)
        ) {
            return trimmed
        }
        return try {
            URI(baseUrl).resolve(trimmed).toString()
        } catch (_: Exception) {
            trimmed
        }
    }
}
