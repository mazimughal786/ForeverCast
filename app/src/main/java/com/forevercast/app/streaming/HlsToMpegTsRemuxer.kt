package com.forevercast.app.streaming

import com.forevercast.app.model.HlsInspectionResult
import com.forevercast.app.model.HlsMediaPlaylist
import com.forevercast.app.model.HlsSegment
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL

/**
 * Fetches unencrypted HLS MPEG-TS segments sequentially (VOD or live sliding window),
 * strips leading non-TS bytes (e.g. ID3 tags), verifies 188-byte packet alignment,
 * and emits a single continuous MPEG-TS byte stream suitable for Forever Premium X.
 */
class HlsToMpegTsRemuxer(
    private val userAgent: String = DEFAULT_USER_AGENT
) {
    companion object {
        const val DEFAULT_USER_AGENT = "ForeverCast/1.0 (Android; MPEG-TS Remuxer)"
    }

    /**
     * Fetches and parses an HLS playlist URL.
     */
    fun inspectPlaylist(playlistUrl: String): HlsInspectionResult {
        val text = fetchText(playlistUrl)
        return HlsPlaylistParser.parse(text, playlistUrl)
    }

    /**
     * Streams a validated media playlist continuously into [output] as aligned 188-byte MPEG-TS packets.
     * Blocks until VOD finishes, receiver disconnects, or [shouldContinue] returns false.
     */
    fun streamTo(
        mediaPlaylistUrl: String,
        output: OutputStream,
        shouldContinue: () -> Boolean,
        onBytesWritten: (Long) -> Unit = {},
        onStatusError: (String) -> Unit = {}
    ) {
        val seenSegmentKeys = LinkedHashSet<String>()
        var initialLoad = true
        var consecutivePlaylistErrors = 0

        while (shouldContinue()) {
            val playlist: HlsMediaPlaylist = try {
                when (val parsed = inspectPlaylist(mediaPlaylistUrl)) {
                    is HlsInspectionResult.Media -> parsed.playlist
                    is HlsInspectionResult.Master -> {
                        // Auto-select best compatible variant if caller passed a master URL
                        val best = parsed.variants.firstOrNull { it.isFullyCompatible }
                            ?: parsed.variants.first()
                        val sub = inspectPlaylist(best.url)
                        if (sub is HlsInspectionResult.Media) sub.playlist
                        else {
                            val msg = (sub as? HlsInspectionResult.Unsupported)?.reason
                                ?: "Selected HLS variant is not a supported MPEG-TS playlist."
                            onStatusError(msg)
                            throw IOException(msg)
                        }
                    }
                    is HlsInspectionResult.Unsupported -> {
                        onStatusError(parsed.reason)
                        throw IOException(parsed.reason)
                    }
                }
            } catch (e: IOException) {
                consecutivePlaylistErrors++
                if (initialLoad || consecutivePlaylistErrors >= 4) {
                    onStatusError(e.message ?: "Failed to load HLS playlist")
                    throw e
                }
                sleepQuietly(1500L, shouldContinue)
                continue
            }

            consecutivePlaylistErrors = 0

            val segmentsToProcess: List<HlsSegment> = if (initialLoad && !playlist.isEndList) {
                // For live HLS, start from the last 2–3 segments for fast receiver lock-on
                val tailCount = 3.coerceAtMost(playlist.segments.size)
                playlist.segments.takeLast(tailCount)
            } else {
                playlist.segments
            }
            initialLoad = false

            var streamedAny = false
            for (segment in segmentsToProcess) {
                if (!shouldContinue()) return
                val key = "${segment.sequence}:${segment.url}"
                if (!seenSegmentKeys.add(key)) continue
                streamedAny = true

                // Bound seen key history for long-running live streams
                while (seenSegmentKeys.size > 200) {
                    val iter = seenSegmentKeys.iterator()
                    if (iter.hasNext()) {
                        iter.next()
                        iter.remove()
                    }
                }

                val written = streamSegment(segment, output, shouldContinue)
                if (written < 0L) {
                    val err = "HLS segment is not valid MPEG-TS (missing 0x47 sync bytes): ${segment.url}"
                    onStatusError(err)
                    throw IOException(err)
                }
                if (written > 0L) {
                    onBytesWritten(written)
                }
            }

            // VOD playlist finished cleanly
            if (playlist.isEndList) {
                return
            }

            // Live sliding window: wait ~half target duration before polling playlist again
            val waitMs = if (streamedAny) {
                (playlist.targetDurationSec * 500L).coerceIn(1000L, 4500L)
            } else {
                1200L
            }
            sleepQuietly(waitMs, shouldContinue)
        }
    }

    private fun streamSegment(
        segment: HlsSegment,
        output: OutputStream,
        shouldContinue: () -> Boolean
    ): Long {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(segment.url).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 6000
                readTimeout = 10000
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", userAgent)
                if (segment.byteRangeLength != null && segment.byteRangeOffset != null) {
                    val end = segment.byteRangeOffset + segment.byteRangeLength - 1
                    setRequestProperty("Range", "bytes=${segment.byteRangeOffset}-$end")
                }
            }
            val code = conn.responseCode
            if (code !in 200..299) {
                throw IOException("Segment HTTP $code for ${segment.url}")
            }
            conn.inputStream.use { input ->
                MpegTsAnalyzer.copyAlignedTsPackets(input, output, shouldContinue)
            }
        } finally {
            runCatching { conn?.disconnect() }
        }
    }

    private fun fetchText(urlStr: String): String {
        var conn: HttpURLConnection? = null
        try {
            conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 6000
                readTimeout = 8000
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", userAgent)
            }
            val code = conn.responseCode
            if (code !in 200..299) {
                throw IOException("Failed to fetch playlist (HTTP $code)")
            }
            return conn.inputStream.use { input ->
                val out = ByteArrayOutputStream()
                val buf = ByteArray(8192)
                var total = 0
                while (total < 4 * 1024 * 1024) {
                    val read = input.read(buf)
                    if (read <= 0) break
                    out.write(buf, 0, read)
                    total += read
                }
                out.toString(Charsets.UTF_8.name())
            }
        } finally {
            runCatching { conn?.disconnect() }
        }
    }

    private fun sleepQuietly(durationMs: Long, shouldContinue: () -> Boolean) {
        val step = 150L
        var elapsed = 0L
        while (elapsed < durationMs && shouldContinue()) {
            try {
                Thread.sleep(step.coerceAtMost(durationMs - elapsed))
            } catch (_: InterruptedException) {
                return
            }
            elapsed += step
        }
    }
}
