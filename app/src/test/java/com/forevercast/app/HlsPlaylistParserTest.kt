package com.forevercast.app

import com.forevercast.app.model.HlsInspectionResult
import com.forevercast.app.streaming.HlsPlaylistParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HlsPlaylistParserTest {

    @Test
    fun parsesMasterPlaylistAndPrioritizesCompatibleH264() {
        val m3u8 = """
            #EXTM3U
            #EXT-X-STREAM-INF:BANDWIDTH=6000000,RESOLUTION=3840x2160,CODECS="hvc1.1.6.L150.B0,mp4a.40.2"
            uhd_hevc/index.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=2800000,RESOLUTION=1280x720,CODECS="avc1.64001f,mp4a.40.2",FRAME-RATE=50.0
            hd_h264/index.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=1200000,RESOLUTION=854x480,CODECS="avc1.4d401f,mp4a.40.2"
            sd_h264/index.m3u8
        """.trimIndent()

        val result = HlsPlaylistParser.parse(m3u8, "https://cdn.example.com/live/master.m3u8")
        assertTrue(result is HlsInspectionResult.Master)
        val master = result as HlsInspectionResult.Master
        assertEquals(3, master.variants.size)
        // Best compatible H.264 720p must come before incompatible HEVC 4K
        assertEquals("https://cdn.example.com/live/hd_h264/index.m3u8", master.variants[0].url)
        assertTrue(master.variants[0].isFullyCompatible)
        assertEquals(720, master.variants[0].height)
        assertFalse(master.variants[2].isFullyCompatible)
        assertEquals("https://cdn.example.com/live/uhd_hevc/index.m3u8", master.variants[2].url)
    }

    @Test
    fun parsesUnencryptedVodMediaPlaylist() {
        val m3u8 = """
            #EXTM3U
            #EXT-X-TARGETDURATION:6
            #EXT-X-MEDIA-SEQUENCE:10
            #EXTINF:6.0,
            seg_10.ts
            #EXTINF:5.5,
            https://other.example.com/seg_11.ts
            #EXT-X-ENDLIST
        """.trimIndent()

        val result = HlsPlaylistParser.parse(m3u8, "http://example.com/vod/list.m3u8")
        assertTrue(result is HlsInspectionResult.Media)
        val media = (result as HlsInspectionResult.Media).playlist
        assertTrue(media.isEndList)
        assertEquals(10L, media.mediaSequence)
        assertEquals(2, media.segments.size)
        assertEquals("http://example.com/vod/seg_10.ts", media.segments[0].url)
        assertEquals(10L, media.segments[0].sequence)
        assertEquals("https://other.example.com/seg_11.ts", media.segments[1].url)
        assertEquals(11L, media.segments[1].sequence)
    }

    @Test
    fun rejectsEncryptedAes128Playlist() {
        val m3u8 = """
            #EXTM3U
            #EXT-X-TARGETDURATION:4
            #EXT-X-KEY:METHOD=AES-128,URI="https://example.com/key.bin"
            #EXTINF:4.0,
            seg0.ts
            #EXT-X-ENDLIST
        """.trimIndent()

        val result = HlsPlaylistParser.parse(m3u8, "https://example.com/enc.m3u8")
        assertTrue(result is HlsInspectionResult.Unsupported)
        assertTrue((result as HlsInspectionResult.Unsupported).reason.contains("encrypted", ignoreCase = true))
    }

    @Test
    fun rejectsFmp4InitMapPlaylist() {
        val m3u8 = """
            #EXTM3U
            #EXT-X-TARGETDURATION:4
            #EXT-X-MAP:URI="init.mp4"
            #EXTINF:4.0,
            seg0.m4s
            #EXT-X-ENDLIST
        """.trimIndent()

        val result = HlsPlaylistParser.parse(m3u8, "https://example.com/fmp4.m3u8")
        assertTrue(result is HlsInspectionResult.Unsupported)
        assertTrue((result as HlsInspectionResult.Unsupported).reason.contains("fMP4", ignoreCase = true))
    }
}
