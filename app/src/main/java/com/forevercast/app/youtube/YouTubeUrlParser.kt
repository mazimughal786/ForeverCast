package com.forevercast.app.youtube

import java.net.URI

data class YouTubeVideoRef(
    val videoId: String,
    val watchUrl: String,
    val thumbnailUrl: String
)

/**
 * Pure JVM parser for standard YouTube URLs and video IDs.
 * Does NOT extract protected streams or bypass YouTube DRM.
 */
object YouTubeUrlParser {

    private val VIDEO_ID_REGEX = Regex("^[A-Za-z0-9_-]{11}$")

    fun parse(input: String): YouTubeVideoRef? {
        val trimmed = input.trim()
        if (trimmed.isEmpty()) return null

        val rawId = if (VIDEO_ID_REGEX.matches(trimmed)) {
            trimmed
        } else {
            extractIdFromUrl(trimmed)
        } ?: return null

        if (!VIDEO_ID_REGEX.matches(rawId)) return null

        return YouTubeVideoRef(
            videoId = rawId,
            watchUrl = "https://www.youtube.com/watch?v=$rawId",
            thumbnailUrl = "https://i.ytimg.com/vi/$rawId/hqdefault.jpg"
        )
    }

    private fun extractIdFromUrl(urlStr: String): String? {
        val normalized = if (urlStr.startsWith("http://", ignoreCase = true) ||
            urlStr.startsWith("https://", ignoreCase = true)
        ) {
            urlStr
        } else {
            "https://$urlStr"
        }

        val uri = try {
            URI(normalized)
        } catch (_: Exception) {
            return null
        }

        val host = uri.host?.lowercase()?.removePrefix("www.")?.removePrefix("m.") ?: return null
        val pathSegments = uri.path?.split('/')?.filter { it.isNotBlank() }.orEmpty()

        return when {
            host == "youtu.be" -> pathSegments.firstOrNull()
            host == "youtube.com" || host == "music.youtube.com" || host == "youtube-nocookie.com" -> {
                val queryId = parseQueryParam(uri.rawQuery, "v")
                when {
                    !queryId.isNullOrBlank() -> queryId
                    pathSegments.size >= 2 && pathSegments[0] in setOf("shorts", "embed", "live", "v") ->
                        pathSegments[1]
                    else -> null
                }
            }
            else -> null
        }
    }

    private fun parseQueryParam(rawQuery: String?, key: String): String? {
        if (rawQuery.isNullOrBlank()) return null
        for (pair in rawQuery.split('&')) {
            val eq = pair.indexOf('=')
            if (eq > 0 && pair.substring(0, eq) == key) {
                return pair.substring(eq + 1)
            }
        }
        return null
    }
}
