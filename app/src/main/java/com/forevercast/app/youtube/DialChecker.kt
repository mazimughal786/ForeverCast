package com.forevercast.app.youtube

import com.forevercast.app.dlna.UpnpXmlParser
import com.forevercast.app.model.DialStatus
import com.forevercast.app.model.DlnaDevice
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL

/**
 * Checks whether a discovered DLNA receiver also advertises the official DIAL protocol
 * (`Application-URL`) and responds for the YouTube app endpoint.
 *
 * Performs a real HTTP check only — never simulates YouTube support.
 */
object DialChecker {

    suspend fun checkYouTubeDialSupport(device: DlnaDevice?): DialStatus = withContext(Dispatchers.IO) {
        if (device == null) {
            return@withContext DialStatus(
                supported = false,
                message = "Connect to a receiver first to check DIAL / YouTube support."
            )
        }
        val appUrl = device.dialApplicationUrl?.trimEnd('/')
        if (appUrl.isNullOrBlank()) {
            return@withContext DialStatus(
                supported = false,
                message = "${device.friendlyName} only advertised DLNA (no DIAL Application-URL). Direct YouTube casting is not exposed by this receiver."
            )
        }

        val checkUrl = "$appUrl/YouTube"
        var conn: HttpURLConnection? = null
        try {
            conn = (URL(checkUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 3000
                readTimeout = 3000
                setRequestProperty("User-Agent", "ForeverCast/1.0 DIAL")
            }
            val code = conn.responseCode
            if (code !in 200..299) {
                return@withContext DialStatus(
                    supported = false,
                    message = "${device.friendlyName} exposes DIAL, but YouTube is not available (HTTP $code)."
                )
            }
            val body = conn.inputStream.use { input ->
                val out = ByteArrayOutputStream()
                val buf = ByteArray(2048)
                var total = 0
                while (total < 32_768) {
                    val read = input.read(buf)
                    if (read <= 0) break
                    out.write(buf, 0, read)
                    total += read
                }
                out.toString(Charsets.UTF_8.name())
            }
            val state = UpnpXmlParser.extractFirstTagValue(body, "state") ?: "unknown"
            DialStatus(
                supported = true,
                appState = state,
                message = "${device.friendlyName} supports DIAL YouTube (state: $state)."
            )
        } catch (e: Exception) {
            DialStatus(
                supported = false,
                message = "DIAL check failed: ${e.message ?: "unreachable"}"
            )
        } finally {
            runCatching { conn?.disconnect() }
        }
    }
}
