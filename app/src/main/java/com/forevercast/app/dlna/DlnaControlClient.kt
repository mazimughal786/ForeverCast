package com.forevercast.app.dlna

import com.forevercast.app.model.DlnaDevice
import com.forevercast.app.model.TransportState
import com.forevercast.app.network.NetworkUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

data class TransportInfo(
    val state: TransportState,
    val status: String,
    val speed: String
)

data class PositionInfo(
    val trackDurationMs: Long,
    val relTimeMs: Long,
    val trackUri: String
)

class DlnaSoapException(
    val httpCode: Int,
    val upnpErrorCode: Int?,
    message: String
) : IOException(message)

/**
 * Lightweight UPnP/DLNA SOAP 1.1 control client for AVTransport, RenderingControl, and ConnectionManager.
 *
 * Strictly prevents sending unsupported M3U8 playlist URLs directly to the receiver.
 */
class DlnaControlClient {

    suspend fun setAvTransportUri(
        device: DlnaDevice,
        uri: String,
        mimeType: String,
        title: String,
        isLive: Boolean = false,
        fileSizeBytes: Long = -1L,
        durationMs: Long = 0L
    ) = withContext(Dispatchers.IO) {
        // Hard safety guard: Forever Premium X does NOT support M3U8 playlists directly
        val lowerUri = uri.lowercase().substringBefore('?')
        val lowerMime = mimeType.lowercase()
        if (lowerUri.endsWith(".m3u8") ||
            lowerUri.endsWith(".m3u") ||
            lowerMime.contains("mpegurl")
        ) {
            throw IllegalArgumentException(
                "Blocked sending M3U8 playlist directly to receiver. Remux to MPEG-TS (video/mp2t) first."
            )
        }

        val didlFull = buildDidlLite(
            uri = uri,
            mimeType = mimeType,
            title = title,
            isLive = isLive,
            fileSizeBytes = fileSizeBytes,
            durationMs = durationMs,
            includeDlnaFlags = true
        )

        val bodyFull = """
            <u:SetAVTransportURI xmlns:u="${device.avTransportServiceType}">
                <InstanceID>0</InstanceID>
                <CurrentURI>${UpnpXmlParser.escapeXml(uri)}</CurrentURI>
                <CurrentURIMetaData>${UpnpXmlParser.escapeXml(didlFull)}</CurrentURIMetaData>
            </u:SetAVTransportURI>
        """.trimIndent()

        try {
            sendSoap(
                controlUrl = device.avTransportControlUrl,
                serviceType = device.avTransportServiceType,
                action = "SetAVTransportURI",
                bodyXml = bodyFull
            )
        } catch (e: DlnaSoapException) {
            // Some satellite receiver firmwares choke on DLNA.ORG_FLAGS or full DIDL-Lite metadata.
            // Retry with minimal standard DIDL-Lite, and if still 402/714, retry with empty metadata.
            if (e.upnpErrorCode in setOf(402, 501, 714) || e.httpCode == 500) {
                val minimalDidl = buildDidlLite(
                    uri = uri,
                    mimeType = mimeType,
                    title = title,
                    isLive = isLive,
                    fileSizeBytes = -1L,
                    durationMs = 0L,
                    includeDlnaFlags = false
                )
                val bodyMinimal = """
                    <u:SetAVTransportURI xmlns:u="${device.avTransportServiceType}">
                        <InstanceID>0</InstanceID>
                        <CurrentURI>${UpnpXmlParser.escapeXml(uri)}</CurrentURI>
                        <CurrentURIMetaData>${UpnpXmlParser.escapeXml(minimalDidl)}</CurrentURIMetaData>
                    </u:SetAVTransportURI>
                """.trimIndent()
                try {
                    sendSoap(
                        controlUrl = device.avTransportControlUrl,
                        serviceType = device.avTransportServiceType,
                        action = "SetAVTransportURI",
                        bodyXml = bodyMinimal
                    )
                } catch (_: DlnaSoapException) {
                    val bodyEmptyMeta = """
                        <u:SetAVTransportURI xmlns:u="${device.avTransportServiceType}">
                            <InstanceID>0</InstanceID>
                            <CurrentURI>${UpnpXmlParser.escapeXml(uri)}</CurrentURI>
                            <CurrentURIMetaData></CurrentURIMetaData>
                        </u:SetAVTransportURI>
                    """.trimIndent()
                    sendSoap(
                        controlUrl = device.avTransportControlUrl,
                        serviceType = device.avTransportServiceType,
                        action = "SetAVTransportURI",
                        bodyXml = bodyEmptyMeta
                    )
                }
            } else {
                throw e
            }
        }
    }

    suspend fun play(device: DlnaDevice) = withContext(Dispatchers.IO) {
        sendSoap(
            controlUrl = device.avTransportControlUrl,
            serviceType = device.avTransportServiceType,
            action = "Play",
            bodyXml = """
                <u:Play xmlns:u="${device.avTransportServiceType}">
                    <InstanceID>0</InstanceID>
                    <Speed>1</Speed>
                </u:Play>
            """.trimIndent()
        )
    }

    suspend fun pause(device: DlnaDevice) = withContext(Dispatchers.IO) {
        sendSoap(
            controlUrl = device.avTransportControlUrl,
            serviceType = device.avTransportServiceType,
            action = "Pause",
            bodyXml = """
                <u:Pause xmlns:u="${device.avTransportServiceType}">
                    <InstanceID>0</InstanceID>
                </u:Pause>
            """.trimIndent()
        )
    }

    suspend fun stop(device: DlnaDevice) = withContext(Dispatchers.IO) {
        sendSoap(
            controlUrl = device.avTransportControlUrl,
            serviceType = device.avTransportServiceType,
            action = "Stop",
            bodyXml = """
                <u:Stop xmlns:u="${device.avTransportServiceType}">
                    <InstanceID>0</InstanceID>
                </u:Stop>
            """.trimIndent()
        )
    }

    suspend fun seek(device: DlnaDevice, positionMs: Long) = withContext(Dispatchers.IO) {
        val target = NetworkUtils.formatUpnpRelTime(positionMs)
        sendSoap(
            controlUrl = device.avTransportControlUrl,
            serviceType = device.avTransportServiceType,
            action = "Seek",
            bodyXml = """
                <u:Seek xmlns:u="${device.avTransportServiceType}">
                    <InstanceID>0</InstanceID>
                    <Unit>REL_TIME</Unit>
                    <Target>$target</Target>
                </u:Seek>
            """.trimIndent()
        )
    }

    suspend fun getTransportInfo(device: DlnaDevice): TransportInfo = withContext(Dispatchers.IO) {
        val xml = sendSoap(
            controlUrl = device.avTransportControlUrl,
            serviceType = device.avTransportServiceType,
            action = "GetTransportInfo",
            bodyXml = """
                <u:GetTransportInfo xmlns:u="${device.avTransportServiceType}">
                    <InstanceID>0</InstanceID>
                </u:GetTransportInfo>
            """.trimIndent(),
            readTimeoutMs = 3000
        )
        val rawState = UpnpXmlParser.extractFirstTagValue(xml, "CurrentTransportState").orEmpty()
        val state = when (rawState.uppercase()) {
            "PLAYING" -> TransportState.PLAYING
            "PAUSED_PLAYBACK" -> TransportState.PAUSED_PLAYBACK
            "TRANSITIONING" -> TransportState.TRANSITIONING
            "STOPPED" -> TransportState.STOPPED
            "NO_MEDIA_PRESENT" -> TransportState.NO_MEDIA_PRESENT
            else -> TransportState.UNKNOWN
        }
        val status = UpnpXmlParser.extractFirstTagValue(xml, "CurrentTransportStatus").orEmpty()
        val speed = UpnpXmlParser.extractFirstTagValue(xml, "CurrentSpeed").orEmpty()
        TransportInfo(state, status, speed)
    }

    suspend fun getPositionInfo(device: DlnaDevice): PositionInfo = withContext(Dispatchers.IO) {
        val xml = sendSoap(
            controlUrl = device.avTransportControlUrl,
            serviceType = device.avTransportServiceType,
            action = "GetPositionInfo",
            bodyXml = """
                <u:GetPositionInfo xmlns:u="${device.avTransportServiceType}">
                    <InstanceID>0</InstanceID>
                </u:GetPositionInfo>
            """.trimIndent(),
            readTimeoutMs = 3000
        )
        val duration = NetworkUtils.parseUpnpTimeToMs(
            UpnpXmlParser.extractFirstTagValue(xml, "TrackDuration")
        )
        val relTime = NetworkUtils.parseUpnpTimeToMs(
            UpnpXmlParser.extractFirstTagValue(xml, "RelTime")
        )
        val uri = UpnpXmlParser.extractFirstTagValue(xml, "TrackURI").orEmpty()
        PositionInfo(duration, relTime, uri)
    }

    suspend fun getVolume(device: DlnaDevice): Int? = withContext(Dispatchers.IO) {
        val rcUrl = device.renderingControlUrl ?: return@withContext null
        val rcType = device.renderingControlServiceType ?: return@withContext null
        return@withContext try {
            val xml = sendSoap(
                controlUrl = rcUrl,
                serviceType = rcType,
                action = "GetVolume",
                bodyXml = """
                    <u:GetVolume xmlns:u="$rcType">
                        <InstanceID>0</InstanceID>
                        <Channel>Master</Channel>
                    </u:GetVolume>
                """.trimIndent(),
                readTimeoutMs = 2500
            )
            UpnpXmlParser.extractFirstTagValue(xml, "CurrentVolume")?.toIntOrNull()?.coerceIn(0, 100)
        } catch (_: Exception) {
            null
        }
    }

    suspend fun setVolume(device: DlnaDevice, volume: Int) = withContext(Dispatchers.IO) {
        val rcUrl = device.renderingControlUrl ?: return@withContext
        val rcType = device.renderingControlServiceType ?: return@withContext
        val clamped = volume.coerceIn(0, 100)
        sendSoap(
            controlUrl = rcUrl,
            serviceType = rcType,
            action = "SetVolume",
            bodyXml = """
                <u:SetVolume xmlns:u="$rcType">
                    <InstanceID>0</InstanceID>
                    <Channel>Master</Channel>
                    <DesiredVolume>$clamped</DesiredVolume>
                </u:SetVolume>
            """.trimIndent()
        )
    }

    suspend fun setMute(device: DlnaDevice, muted: Boolean) = withContext(Dispatchers.IO) {
        val rcUrl = device.renderingControlUrl ?: return@withContext
        val rcType = device.renderingControlServiceType ?: return@withContext
        sendSoap(
            controlUrl = rcUrl,
            serviceType = rcType,
            action = "SetMute",
            bodyXml = """
                <u:SetMute xmlns:u="$rcType">
                    <InstanceID>0</InstanceID>
                    <Channel>Master</Channel>
                    <DesiredMute>${if (muted) 1 else 0}</DesiredMute>
                </u:SetMute>
            """.trimIndent()
        )
    }

    /**
     * Queries ConnectionManager:GetProtocolInfo to verify whether the receiver explicitly lists
     * `video/mp2t` support.
     */
    suspend fun checkMpegTsSupport(device: DlnaDevice): Boolean? = withContext(Dispatchers.IO) {
        val cmUrl = device.connectionManagerUrl ?: return@withContext null
        val cmType = device.connectionManagerServiceType ?: return@withContext null
        return@withContext try {
            val xml = sendSoap(
                controlUrl = cmUrl,
                serviceType = cmType,
                action = "GetProtocolInfo",
                bodyXml = """<u:GetProtocolInfo xmlns:u="$cmType" />""",
                readTimeoutMs = 3000
            )
            val sink = UpnpXmlParser.extractFirstTagValue(xml, "Sink").orEmpty().lowercase()
            when {
                sink.isBlank() -> null
                sink.contains("video/mp2t") || sink.contains("video/vnd.dlna.mpeg-tts") -> true
                sink.contains("http-get:*:*:*") -> true
                else -> false
            }
        } catch (_: Exception) {
            null
        }
    }

    internal fun buildDidlLite(
        uri: String,
        mimeType: String,
        title: String,
        isLive: Boolean,
        fileSizeBytes: Long,
        durationMs: Long,
        includeDlnaFlags: Boolean
    ): String {
        val safeTitle = UpnpXmlParser.escapeXml(title.ifBlank { "ForeverCast Video" })
        val safeUri = UpnpXmlParser.escapeXml(uri)
        val protocolInfo = if (includeDlnaFlags) {
            val opFlag = if (isLive || fileSizeBytes <= 0L) "00" else "01"
            "http-get:*:$mimeType:DLNA.ORG_OP=$opFlag;DLNA.ORG_CI=0;DLNA.ORG_FLAGS=01700000000000000000000000000000"
        } else {
            "http-get:*:$mimeType:*"
        }
        val sizeAttr = if (fileSizeBytes > 0L) """ size="$fileSizeBytes"""" else ""
        val durationAttr = if (!isLive && durationMs > 0L) {
            """ duration="${NetworkUtils.formatUpnpRelTime(durationMs)}""""
        } else {
            ""
        }
        return buildString {
            append("""<DIDL-Lite xmlns="urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/" """)
            append("""xmlns:dc="http://purl.org/dc/elements/1.1/" """)
            append("""xmlns:upnp="urn:schemas-upnp-org:metadata-1-0/upnp/">""")
            append("""<item id="0" parentID="-1" restricted="1">""")
            append("""<dc:title>$safeTitle</dc:title>""")
            append("""<upnp:class>object.item.videoItem</upnp:class>""")
            append("""<res protocolInfo="$protocolInfo"$sizeAttr$durationAttr>$safeUri</res>""")
            append("""</item>""")
            append("""</DIDL-Lite>""")
        }
    }

    private fun sendSoap(
        controlUrl: String,
        serviceType: String,
        action: String,
        bodyXml: String,
        connectTimeoutMs: Int = 3500,
        readTimeoutMs: Int = 5000
    ): String {
        val envelope = """
            <?xml version="1.0" encoding="utf-8"?>
            <s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/" s:encodingStyle="http://schemas.xmlsoap.org/soap/encoding/">
                <s:Body>
                    $bodyXml
                </s:Body>
            </s:Envelope>
        """.trimIndent().toByteArray(Charsets.UTF_8)

        var conn: HttpURLConnection? = null
        try {
            conn = (URL(controlUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                connectTimeout = connectTimeoutMs
                readTimeout = readTimeoutMs
                setFixedLengthStreamingMode(envelope.size)
                setRequestProperty("Content-Type", "text/xml; charset=\"utf-8\"")
                setRequestProperty("SOAPACTION", "\"$serviceType#$action\"")
                setRequestProperty("User-Agent", "ForeverCast/1.0 UPnP/1.0 DLNADOC/1.50")
                setRequestProperty("Connection", "close")
            }

            conn.outputStream.use { it.write(envelope) }

            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val responseText = stream?.use { input ->
                val out = ByteArrayOutputStream()
                val buf = ByteArray(4096)
                while (true) {
                    val read = input.read(buf)
                    if (read <= 0) break
                    out.write(buf, 0, read)
                }
                out.toString(Charsets.UTF_8.name())
            }.orEmpty()

            if (code !in 200..299) {
                val upnpCode = UpnpXmlParser.extractFirstTagValue(responseText, "errorCode")?.toIntOrNull()
                val upnpDesc = UpnpXmlParser.extractFirstTagValue(responseText, "errorDescription")
                throw DlnaSoapException(
                    httpCode = code,
                    upnpErrorCode = upnpCode,
                    message = mapUpnpError(action, code, upnpCode, upnpDesc)
                )
            }
            return responseText
        } finally {
            runCatching { conn?.disconnect() }
        }
    }

    private fun mapUpnpError(
        action: String,
        httpCode: Int,
        upnpCode: Int?,
        upnpDesc: String?
    ): String {
        val friendly = when (upnpCode) {
            401 -> "Action '$action' is not supported by this receiver."
            402 -> "Invalid command arguments sent to receiver."
            501 -> "Receiver rejected '$action' (Action Failed)."
            701 -> "Receiver is not ready for '$action' right now (transition not available)."
            704 -> "Format error: receiver cannot read this video stream."
            705 -> "Receiver transport is locked."
            710 -> "Seek mode not supported for this stream."
            711 -> "Illegal seek target position."
            714 -> "Unsupported MIME type or video format rejected by receiver."
            716 -> "Receiver could not reach the stream URL (resource not found)."
            718 -> "Invalid AVTransport instance."
            else -> upnpDesc?.takeIf { it.isNotBlank() } ?: "HTTP $httpCode during '$action'."
        }
        return if (upnpCode != null) "DLNA Error $upnpCode: $friendly" else friendly
    }
}
