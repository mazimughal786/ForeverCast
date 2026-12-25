package com.forevercast.app

import com.forevercast.app.model.StreamDeliveryMode
import com.forevercast.app.streaming.LocalMediaServer
import com.forevercast.app.streaming.StreamSourceSpec
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.net.HttpURLConnection
import java.net.URL

class LocalMediaServerTest {

    @Test
    fun servesDirectMpegTsWithDlnaHeadersAndRangeSupport() {
        val sample = ByteArray(188 * 4) { (it % 188).toByte() }
        for (i in 0 until 4) sample[i * 188] = 0x47

        LocalMediaServer(preferredPort = 0, hostIpProvider = { "127.0.0.1" }).use { server ->
            val streamUrl = server.registerStream(
                StreamSourceSpec.LocalDirect(
                    title = "Sample TS",
                    mode = StreamDeliveryMode.DIRECT_MPEG_TS,
                    mimeType = "video/mp2t",
                    totalSizeBytes = sample.size.toLong(),
                    openStream = { ByteArrayInputStream(sample) }
                )
            )
            assertTrue(streamUrl.endsWith(".ts"))

            // Health endpoint
            val healthConn = URL("http://127.0.0.1:${server.port}/health").openConnection() as HttpURLConnection
            assertEquals(200, healthConn.responseCode)
            healthConn.disconnect()

            // Full GET
            val getConn = URL(streamUrl).openConnection() as HttpURLConnection
            assertEquals(200, getConn.responseCode)
            assertEquals("video/mp2t", getConn.contentType)
            assertEquals("Streaming", getConn.getHeaderField("transferMode.dlna.org"))
            assertTrue(getConn.getHeaderField("contentFeatures.dlna.org").contains("DLNA.ORG_OP=01"))
            val fullBody = getConn.inputStream.readBytes()
            assertArrayEquals(sample, fullBody)
            getConn.disconnect()

            // Byte-range GET (206 Partial Content)
            val rangeConn = URL(streamUrl).openConnection() as HttpURLConnection
            rangeConn.setRequestProperty("Range", "bytes=188-375")
            assertEquals(206, rangeConn.responseCode)
            assertEquals("bytes 188-375/${sample.size}", rangeConn.getHeaderField("Content-Range"))
            val part = rangeConn.inputStream.readBytes()
            assertArrayEquals(sample.copyOfRange(188, 376), part)
            rangeConn.disconnect()

            // HEAD
            val headConn = URL(streamUrl).openConnection() as HttpURLConnection
            headConn.requestMethod = "HEAD"
            assertEquals(200, headConn.responseCode)
            assertEquals("video/mp2t", headConn.contentType)
            headConn.disconnect()

            // 404
            val missConn = URL("http://127.0.0.1:${server.port}/stream/nonexistent.ts").openConnection() as HttpURLConnection
            assertEquals(404, missConn.responseCode)
            missConn.disconnect()
        }
    }
}
