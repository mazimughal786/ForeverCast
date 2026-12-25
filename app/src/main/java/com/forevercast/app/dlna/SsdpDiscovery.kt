package com.forevercast.app.dlna

import android.content.Context
import android.net.wifi.WifiManager
import com.forevercast.app.model.DlnaDevice
import com.forevercast.app.network.NetworkUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.SocketTimeoutException
import java.net.URL

/**
 * Discovers UPnP/DLNA MediaRenderers on the local Wi-Fi network using SSDP M-SEARCH
 * (239.255.255.250:1900) and fetches their device description XML.
 */
class SsdpDiscovery(private val context: Context) {

    companion object {
        private const val SSDP_ADDRESS = "239.255.255.250"
        private const val SSDP_PORT = 1900
        private val SEARCH_TARGETS = listOf(
            "urn:schemas-upnp-org:device:MediaRenderer:1",
            "urn:schemas-upnp-org:service:AVTransport:1",
            "urn:dial-multiscreen-org:service:dial:1",
            "ssdp:all"
        )
    }

    suspend fun discover(
        timeoutMs: Long = 4500L,
        onDeviceFound: (DlnaDevice) -> Unit = {}
    ): List<DlnaDevice> = withContext(Dispatchers.IO) {
        val wifiManager = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        val multicastLock = wifiManager?.createMulticastLock("ForeverCast:SSDP")?.apply {
            setReferenceCounted(false)
            runCatching { acquire() }
        }

        val discoveredLocations = mutableSetOf<String>()
        val dialAppUrlsByHost = mutableMapOf<String, String>()
        val devicesByUdn = linkedMapOf<String, DlnaDevice>()
        var socket: DatagramSocket? = null

        try {
            socket = DatagramSocket(null).apply {
                reuseAddress = true
                broadcast = true
                soTimeout = 700
                bind(InetSocketAddress(0))
            }
            val group = InetAddress.getByName(SSDP_ADDRESS)

            fun sendBurst() {
                for (st in SEARCH_TARGETS) {
                    val msg = buildMSearch(st)
                    val bytes = msg.toByteArray(Charsets.US_ASCII)
                    val packet = DatagramPacket(bytes, bytes.size, group, SSDP_PORT)
                    runCatching { socket.send(packet) }
                }
            }

            sendBurst()
            val startMs = System.currentTimeMillis()
            var secondBurstSent = false
            val buffer = ByteArray(4096)

            while (System.currentTimeMillis() - startMs < timeoutMs) {
                currentCoroutineContext().ensureActive()
                if (!secondBurstSent && System.currentTimeMillis() - startMs > 1200L) {
                    sendBurst()
                    secondBurstSent = true
                }

                val packet = DatagramPacket(buffer, buffer.size)
                try {
                    socket.receive(packet)
                } catch (_: SocketTimeoutException) {
                    continue
                } catch (_: Exception) {
                    break
                }

                val text = String(packet.data, 0, packet.length, Charsets.UTF_8)
                val headers = parseHeaders(text)
                val nts = headers["nts"]
                if (nts.equals("ssdp:byebye", ignoreCase = true)) continue

                val location = headers["location"]?.takeIf {
                    it.startsWith("http://", ignoreCase = true) ||
                        it.startsWith("https://", ignoreCase = true)
                } ?: continue

                if (!discoveredLocations.add(location)) continue

                val host = NetworkUtils.extractHost(location)
                val stOrNt = headers["st"] ?: headers["nt"] ?: ""

                // Fetch description XML and check for optional Application-URL (DIAL) header
                val fetched = fetchDescription(location)
                if (fetched != null) {
                    if (!fetched.dialAppUrl.isNullOrBlank() && host.isNotBlank()) {
                        dialAppUrlsByHost[host] = fetched.dialAppUrl
                    }
                    val dialUrl = fetched.dialAppUrl ?: dialAppUrlsByHost[host]
                    val device = UpnpXmlParser.parseDeviceDescription(
                        xml = fetched.body,
                        descriptionUrl = location,
                        dialApplicationUrl = dialUrl
                    )
                    if (device != null) {
                        val existing = devicesByUdn[device.udn]
                        val merged = if (existing != null) {
                            device.copy(
                                dialApplicationUrl = device.dialApplicationUrl ?: existing.dialApplicationUrl,
                                lastSeenMs = System.currentTimeMillis()
                            )
                        } else {
                            device
                        }
                        devicesByUdn[merged.udn] = merged
                        onDeviceFound(merged)
                    } else if (stOrNt.contains("dial", ignoreCase = true) && !fetched.dialAppUrl.isNullOrBlank()) {
                        // Attach DIAL URL to any already-found renderer at same IP
                        devicesByUdn.entries.filter { it.value.ipAddress == host }.forEach { (udn, dev) ->
                            if (dev.dialApplicationUrl == null) {
                                val updated = dev.copy(dialApplicationUrl = fetched.dialAppUrl)
                                devicesByUdn[udn] = updated
                                onDeviceFound(updated)
                            }
                        }
                    }
                }
            }
        } finally {
            runCatching { socket?.close() }
            runCatching {
                if (multicastLock?.isHeld == true) {
                    multicastLock.release()
                }
            }
        }

        // Prioritize Forever / STB devices first, then alphabetically
        devicesByUdn.values.sortedWith(
            compareByDescending<DlnaDevice> { it.isForeverHint }
                .thenBy { it.friendlyName.lowercase() }
        )
    }

    /**
     * Fetches and parses a UPnP device description URL directly (used for manual connect
     * and auto-reconnect).
     */
    suspend fun fetchDevice(descriptionUrl: String): DlnaDevice? = withContext(Dispatchers.IO) {
        val fetched = fetchDescription(descriptionUrl) ?: return@withContext null
        UpnpXmlParser.parseDeviceDescription(
            xml = fetched.body,
            descriptionUrl = descriptionUrl,
            dialApplicationUrl = fetched.dialAppUrl
        )
    }

    /**
     * Probes common UPnP description endpoints on a manually supplied receiver IP address.
     */
    suspend fun probeManualIp(ipOrUrl: String): DlnaDevice? = withContext(Dispatchers.IO) {
        val trimmed = ipOrUrl.trim()
        if (trimmed.isBlank()) return@withContext null

        if (trimmed.startsWith("http://", ignoreCase = true) ||
            trimmed.startsWith("https://", ignoreCase = true)
        ) {
            return@withContext fetchDevice(trimmed)
        }

        val candidates = listOf(
            // Common ports & paths used by satellite receivers (Sunplus/Forever, Linux STB, GStreamer, MiniDLNA/Platinum/Cling)
            "http://$trimmed/description.xml",
            "http://$trimmed:49152/description.xml",
            "http://$trimmed:49152/dmr/description.xml",
            "http://$trimmed:49153/description.xml",
            "http://$trimmed:49154/description.xml",
            "http://$trimmed:38400/MediaRenderer.xml",
            "http://$trimmed:38400/description.xml",
            "http://$trimmed:2869/upnphost/udhisapi.dll?content=uuid:0",
            "http://$trimmed:8080/description.xml",
            "http://$trimmed:8080/dmr.xml",
            "http://$trimmed:9197/dmr",
            "http://$trimmed:1900/description.xml",
            "http://$trimmed:50001/desc/device.xml",
            "http://$trimmed:52235/dmr/SamsungMRDesc.xml",
            "http://$trimmed:60000/upnp/dev/desc.xml",
            "http://$trimmed:1024/description.xml"
        )
        for (url in candidates) {
            currentCoroutineContext().ensureActive()
            val dev = fetchDevice(url)
            if (dev != null) return@withContext dev
        }
        null
    }

    private data class FetchedDescription(
        val body: String,
        val dialAppUrl: String?
    )

    private fun fetchDescription(urlStr: String): FetchedDescription? {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 2500
                readTimeout = 3500
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", "ForeverCast/1.0 UPnP/1.0 DLNADOC/1.50")
                setRequestProperty("Connection", "close")
            }
            val code = conn.responseCode
            if (code !in 200..299) return null
            val dialUrl = conn.getHeaderField("Application-URL")?.takeIf { it.isNotBlank() }
            val body = conn.inputStream.use { input ->
                val out = ByteArrayOutputStream()
                val buf = ByteArray(4096)
                var total = 0
                while (total < 262_144) { // 256 KB safety cap
                    val read = input.read(buf)
                    if (read <= 0) break
                    out.write(buf, 0, read)
                    total += read
                }
                out.toString(Charsets.UTF_8.name())
            }
            FetchedDescription(body, dialUrl)
        } catch (_: Exception) {
            null
        } finally {
            runCatching { conn?.disconnect() }
        }
    }

    private fun buildMSearch(st: String): String =
        buildString {
            append("M-SEARCH * HTTP/1.1\r\n")
            append("HOST: $SSDP_ADDRESS:$SSDP_PORT\r\n")
            append("MAN: \"ssdp:discover\"\r\n")
            append("MX: 2\r\n")
            append("ST: $st\r\n")
            append("USER-AGENT: ForeverCast/1.0 UPnP/1.0 DLNADOC/1.50\r\n")
            append("\r\n")
        }

    internal fun parseHeaders(packetText: String): Map<String, String> {
        val map = mutableMapOf<String, String>()
        val lines = packetText.split("\r\n", "\n")
        for (line in lines.drop(1)) {
            val idx = line.indexOf(':')
            if (idx <= 0) continue
            val key = line.substring(0, idx).trim().lowercase()
            val value = line.substring(idx + 1).trim()
            if (key.isNotEmpty() && value.isNotEmpty()) {
                map[key] = value
            }
        }
        return map
    }
}
