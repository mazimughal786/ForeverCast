package com.forevercast.app

import com.forevercast.app.youtube.YouTubeUrlParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class YouTubeUrlParserTest {

    @Test
    fun parsesStandardFormats() {
        val watch = YouTubeUrlParser.parse("https://www.youtube.com/watch?v=dQw4w9WgXcQ&t=42s")
        assertNotNull(watch)
        assertEquals("dQw4w9WgXcQ", watch!!.videoId)
        assertEquals("https://www.youtube.com/watch?v=dQw4w9WgXcQ", watch.watchUrl)

        assertEquals("dQw4w9WgXcQ", YouTubeUrlParser.parse("https://youtu.be/dQw4w9WgXcQ")?.videoId)
        assertEquals("dQw4w9WgXcQ", YouTubeUrlParser.parse("https://m.youtube.com/shorts/dQw4w9WgXcQ")?.videoId)
        assertEquals("dQw4w9WgXcQ", YouTubeUrlParser.parse("https://www.youtube.com/live/dQw4w9WgXcQ")?.videoId)
        assertEquals("dQw4w9WgXcQ", YouTubeUrlParser.parse("dQw4w9WgXcQ")?.videoId)
    }

    @Test
    fun rejectsNonYouTubeUrls() {
        assertNull(YouTubeUrlParser.parse("https://example.com/watch?v=dQw4w9WgXcQ"))
        assertNull(YouTubeUrlParser.parse("not-a-valid-id"))
        assertNull(YouTubeUrlParser.parse(""))
    }
}
