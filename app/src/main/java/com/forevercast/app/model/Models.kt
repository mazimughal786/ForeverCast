package com.forevercast.app.model

/**
 * Discovered UPnP / DLNA MediaRenderer device.
 */
data class DlnaDevice(
    val udn: String,
    val friendlyName: String,
    val ipAddress: String,
    val descriptionUrl: String,
    val avTransportControlUrl: String,
    val avTransportServiceType: String = "urn:schemas-upnp-org:service:AVTransport:1",
    val renderingControlUrl: String? = null,
    val renderingControlServiceType: String? = null,
    val connectionManagerUrl: String? = null,
    val connectionManagerServiceType: String? = null,
    val manufacturer: String = "",
    val modelName: String = "",
    val modelDescription: String = "",
    val dialApplicationUrl: String? = null,
    val isForeverHint: Boolean = false,
    val supportsMpegTsProtocol: Boolean? = null,
    val lastSeenMs: Long = System.currentTimeMillis()
) {
    val displaySubtitle: String
        get() = buildList {
            if (modelName.isNotBlank() && !friendlyName.contains(modelName, ignoreCase = true)) {
                add(modelName)
            } else if (manufacturer.isNotBlank() && !friendlyName.contains(manufacturer, ignoreCase = true)) {
                add(manufacturer)
            }
            add(ipAddress)
        }.joinToString(" • ")
}

enum class ConnectionState {
    DISCONNECTED,
    CONNECTING,
    CONNECTED,
    RECONNECTING,
    ERROR
}

enum class TransportState {
    UNKNOWN,
    STOPPED,
    PLAYING,
    PAUSED_PLAYBACK,
    TRANSITIONING,
    NO_MEDIA_PRESENT
}

data class PlaybackStatus(
    val transportState: TransportState = TransportState.UNKNOWN,
    val transportStatus: String = "",
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val activeUri: String = "",
    val activeTitle: String = "",
    val activeMimeType: String = "",
    val isLive: Boolean = false,
    val volume: Int? = null,
    val muted: Boolean = false,
    val lastError: String? = null
)

enum class ContainerFormat(val label: String) {
    MPEG_TS("MPEG-TS"),
    HLS_PLAYLIST("HLS (.m3u8)"),
    MP4("MP4 / MOV"),
    MKV_WEBM("MKV / WebM"),
    AVI("AVI"),
    FLV("FLV"),
    UNKNOWN("Unknown")
}

enum class StreamDeliveryMode(val label: String, val mimeType: String) {
    DIRECT_MPEG_TS("Direct MPEG-TS", "video/mp2t"),
    HLS_REMUX_TO_TS("HLS → MPEG-TS Remux", "video/mp2t"),
    MP4_REMUX_TO_TS("MP4 → MPEG-TS Remux", "video/mp2t"),
    DIRECT_MP4_PROXY("Direct MP4 (Fallback)", "video/mp4")
}

data class HlsVariant(
    val url: String,
    val bandwidthBps: Long,
    val width: Int? = null,
    val height: Int? = null,
    val codecs: String = "",
    val frameRate: Double? = null,
    val videoCompatible: Boolean = true,
    val audioCompatible: Boolean = true,
    val compatibilityNote: String? = null
) {
    val label: String
        get() {
            val res = if (width != null && height != null) "${height}p (${width}×${height})" else "Auto"
            val kbps = if (bandwidthBps > 0) "${bandwidthBps / 1000} kbps" else ""
            val fps = if (frameRate != null && frameRate >= 40.0) "${frameRate.toInt()}fps" else ""
            return listOf(res, fps, kbps).filter { it.isNotBlank() }.joinToString(" • ")
        }

    val isFullyCompatible: Boolean get() = videoCompatible && audioCompatible
}

data class HlsMediaPlaylist(
    val url: String,
    val targetDurationSec: Int,
    val mediaSequence: Long,
    val isEndList: Boolean,
    val segments: List<HlsSegment>,
    val encryptionMethod: String? = null,
    val hasInitMap: Boolean = false,
    val hasDiscontinuity: Boolean = false
)

data class HlsSegment(
    val sequence: Long,
    val url: String,
    val durationSec: Double,
    val discontinuity: Boolean = false,
    val byteRangeLength: Long? = null,
    val byteRangeOffset: Long? = null
)

sealed class HlsInspectionResult {
    data class Master(
        val url: String,
        val variants: List<HlsVariant>
    ) : HlsInspectionResult()

    data class Media(
        val playlist: HlsMediaPlaylist,
        val codecNote: String? = null
    ) : HlsInspectionResult()

    data class Unsupported(
        val reason: String
    ) : HlsInspectionResult()
}

data class DialStatus(
    val supported: Boolean,
    val appState: String? = null,
    val message: String
)

data class StreamServerStatus(
    val isRunning: Boolean = false,
    val hostIp: String? = null,
    val port: Int = 0,
    val activeStreamUrl: String? = null,
    val activeMimeType: String? = null,
    val activeMode: StreamDeliveryMode? = null,
    val bytesServed: Long = 0L,
    val activeClients: Int = 0,
    val lastError: String? = null
)

data class CastSourceInspection(
    val sourceLabel: String,
    val sourceUri: String,
    val isLocal: Boolean,
    val format: ContainerFormat,
    val recommendedMode: StreamDeliveryMode? = null,
    val availableModes: List<StreamDeliveryMode> = emptyList(),
    val hlsVariants: List<HlsVariant> = emptyList(),
    val selectedVariant: HlsVariant? = null,
    val isLive: Boolean = false,
    val durationMs: Long = 0L,
    val fileSizeBytes: Long = -1L,
    val compatibilityWarning: String? = null,
    val blockingError: String? = null
)
