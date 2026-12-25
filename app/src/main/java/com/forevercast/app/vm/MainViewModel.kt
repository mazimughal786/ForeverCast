package com.forevercast.app.vm

import android.app.Application
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.forevercast.app.ForeverCastApp
import com.forevercast.app.model.CastSourceInspection
import com.forevercast.app.model.ConnectionState
import com.forevercast.app.model.ContainerFormat
import com.forevercast.app.model.DialStatus
import com.forevercast.app.model.DlnaDevice
import com.forevercast.app.model.HlsInspectionResult
import com.forevercast.app.model.HlsVariant
import com.forevercast.app.model.PlaybackStatus
import com.forevercast.app.model.StreamDeliveryMode
import com.forevercast.app.model.StreamServerStatus
import com.forevercast.app.model.TransportState
import com.forevercast.app.network.NetworkUtils
import com.forevercast.app.streaming.FileChannelSource
import com.forevercast.app.streaming.HlsToMpegTsRemuxer
import com.forevercast.app.streaming.Mp4ToMpegTsRemuxer
import com.forevercast.app.streaming.MpegTsAnalyzer
import com.forevercast.app.streaming.StreamSourceSpec
import com.forevercast.app.streaming.StreamingService
import com.forevercast.app.youtube.DialChecker
import com.forevercast.app.youtube.YouTubeUrlParser
import com.forevercast.app.youtube.YouTubeVideoRef
import com.google.android.gms.cast.MediaInfo
import com.google.android.gms.cast.MediaLoadRequestData
import com.google.android.gms.cast.MediaMetadata
import com.google.android.gms.cast.framework.CastContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.FileInputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

enum class AppTab(val label: String) {
    HOME("Home"),
    RECEIVERS("Receivers"),
    CAST("Cast"),
    YOUTUBE("YouTube")
}

class MainViewModel(application: Application) : AndroidViewModel(application) {

    private val app = application as ForeverCastApp
    private val repo = app.receiverRepository
    private val control = repo.controlClient
    private val server = app.mediaServer
    private val hlsRemuxer = HlsToMpegTsRemuxer()

    val devices: StateFlow<List<DlnaDevice>> = repo.devices
    val isScanning: StateFlow<Boolean> = repo.isScanning
    val connectedDevice: StateFlow<DlnaDevice?> = repo.connectedDevice
    val connectionState: StateFlow<ConnectionState> = repo.connectionState
    val connectionMessage: StateFlow<String?> = repo.connectionMessage
    val autoReconnectEnabled: StateFlow<Boolean> = repo.autoReconnectEnabled
    val playbackStatus: StateFlow<PlaybackStatus> = repo.playbackStatus
    val serverStatus: StateFlow<StreamServerStatus> = server.status

    private val _selectedTab = MutableStateFlow(AppTab.HOME)
    val selectedTab: StateFlow<AppTab> = _selectedTab.asStateFlow()

    private val _urlInput = MutableStateFlow("")
    val urlInput: StateFlow<String> = _urlInput.asStateFlow()

    private val _isInspecting = MutableStateFlow(false)
    val isInspecting: StateFlow<Boolean> = _isInspecting.asStateFlow()

    private val _isCastingBusy = MutableStateFlow(false)
    val isCastingBusy: StateFlow<Boolean> = _isCastingBusy.asStateFlow()

    private val _inspection = MutableStateFlow<CastSourceInspection?>(null)
    val inspection: StateFlow<CastSourceInspection?> = _inspection.asStateFlow()

    private val _selectedMode = MutableStateFlow<StreamDeliveryMode?>(null)
    val selectedMode: StateFlow<StreamDeliveryMode?> = _selectedMode.asStateFlow()

    private val _selectedVariant = MutableStateFlow<HlsVariant?>(null)
    val selectedVariant: StateFlow<HlsVariant?> = _selectedVariant.asStateFlow()

    private val _castFeedback = MutableStateFlow<Pair<Boolean, String>?>(null) // isError to message
    val castFeedback: StateFlow<Pair<Boolean, String>?> = _castFeedback.asStateFlow()

    private val _previewUrl = MutableStateFlow<String?>(null)
    val previewUrl: StateFlow<String?> = _previewUrl.asStateFlow()

    private val _youtubeInput = MutableStateFlow("")
    val youtubeInput: StateFlow<String> = _youtubeInput.asStateFlow()

    private val _youtubeRef = MutableStateFlow<YouTubeVideoRef?>(null)
    val youtubeRef: StateFlow<YouTubeVideoRef?> = _youtubeRef.asStateFlow()

    private val _dialStatus = MutableStateFlow<DialStatus?>(null)
    val dialStatus: StateFlow<DialStatus?> = _dialStatus.asStateFlow()

    private val _isCheckingDial = MutableStateFlow(false)
    val isCheckingDial: StateFlow<Boolean> = _isCheckingDial.asStateFlow()

    private val _googleCastAvailable = MutableStateFlow(false)
    val googleCastAvailable: StateFlow<Boolean> = _googleCastAvailable.asStateFlow()

    private val _phoneWifiIp = MutableStateFlow<String?>(null)
    val phoneWifiIp: StateFlow<String?> = _phoneWifiIp.asStateFlow()

    init {
        refreshWifiInfo()
        checkGoogleCastAvailability()
        // Auto-start SSDP scan once on launch so receivers appear quickly
        repo.startDiscovery()
    }

    fun selectTab(tab: AppTab) {
        _selectedTab.value = tab
        refreshWifiInfo()
    }

    fun refreshWifiInfo() {
        _phoneWifiIp.value = NetworkUtils.getLocalIpv4Address(app)
    }

    fun startDiscovery() {
        refreshWifiInfo()
        repo.startDiscovery()
    }

    fun connectReceiver(device: DlnaDevice) {
        repo.connect(device)
    }

    fun disconnectReceiver() {
        viewModelScope.launch {
            val dev = connectedDevice.value
            if (dev != null) {
                runCatching { control.stop(dev) }
            }
            server.clearActiveStream()
            StreamingService.stop(app)
            repo.disconnect(clearSaved = false)
            _dialStatus.value = null
        }
    }

    fun connectManualIp(ipOrUrl: String, onResult: (Boolean, String) -> Unit) {
        repo.connectManualIp(ipOrUrl, onResult)
    }

    fun setAutoReconnect(enabled: Boolean) {
        repo.setAutoReconnect(enabled)
    }

    fun updateUrlInput(value: String) {
        _urlInput.value = value
    }

    fun updateSelectedMode(mode: StreamDeliveryMode) {
        _selectedMode.value = mode
    }

    fun updateSelectedVariant(variant: HlsVariant) {
        _selectedVariant.value = variant
    }

    fun clearFeedback() {
        _castFeedback.value = null
    }

    fun togglePreview(url: String?) {
        _previewUrl.value = if (_previewUrl.value == url) null else url
    }

    fun handleIncomingIntent(intent: Intent?) {
        if (intent?.action != Intent.ACTION_SEND) return
        val type = intent.type.orEmpty()
        if (type.startsWith("video/")) {
            @Suppress("DEPRECATION")
            val uri = intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM) ?: return
            _selectedTab.value = AppTab.CAST
            inspectLocalUri(uri)
        } else if (type == "text/plain") {
            val shared = intent.getStringExtra(Intent.EXTRA_TEXT)?.trim() ?: return
            val urlMatch = Regex("""https?://\S+""").find(shared)?.value ?: shared
            val yt = YouTubeUrlParser.parse(urlMatch)
            if (yt != null) {
                _youtubeInput.value = yt.watchUrl
                _youtubeRef.value = yt
                _selectedTab.value = AppTab.YOUTUBE
            } else if (urlMatch.startsWith("http://") || urlMatch.startsWith("https://")) {
                _urlInput.value = urlMatch
                _selectedTab.value = AppTab.CAST
                inspectRemoteUrl(urlMatch)
            }
        }
    }

    fun inspectLocalUri(uri: Uri) {
        viewModelScope.launch {
            _isInspecting.value = true
            _castFeedback.value = null
            _previewUrl.value = null
            val result = withContext(Dispatchers.IO) {
                analyzeLocalUri(uri)
            }
            _inspection.value = result
            _selectedMode.value = result.recommendedMode
            _selectedVariant.value = null
            _isInspecting.value = false
            if (result.blockingError != null) {
                _castFeedback.value = true to result.blockingError
            }
        }
    }

    fun inspectRemoteUrl(rawUrl: String) {
        val url = rawUrl.trim()
        if (url.isEmpty()) {
            _castFeedback.value = true to "Enter a video URL (MPEG-TS .ts, compatible HLS .m3u8, or direct .mp4)."
            return
        }
        // Redirect accidental YouTube URLs cleanly to the YouTube tab
        val yt = YouTubeUrlParser.parse(url)
        if (yt != null) {
            _youtubeInput.value = yt.watchUrl
            _youtubeRef.value = yt
            _selectedTab.value = AppTab.YOUTUBE
            _castFeedback.value = false to "Detected a YouTube link — opened in the YouTube section (DRM/Cast rules apply)."
            return
        }
        if (!url.startsWith("http://", ignoreCase = true) &&
            !url.startsWith("https://", ignoreCase = true)
        ) {
            _castFeedback.value = true to "URL must start with http:// or https://"
            return
        }

        viewModelScope.launch {
            _isInspecting.value = true
            _castFeedback.value = null
            _previewUrl.value = null
            val result = withContext(Dispatchers.IO) {
                analyzeRemoteUrl(url)
            }
            _inspection.value = result
            _selectedMode.value = result.recommendedMode
            _selectedVariant.value = result.selectedVariant
            _isInspecting.value = false
            if (result.blockingError != null) {
                _castFeedback.value = true to result.blockingError
            }
        }
    }

    fun castCurrentSource() {
        val device = connectedDevice.value
        if (device == null) {
            _castFeedback.value = true to "Connect to your Forever Premium X receiver first."
            _selectedTab.value = AppTab.RECEIVERS
            return
        }
        val info = _inspection.value
        if (info == null) {
            _castFeedback.value = true to "Select a local video or inspect an online URL first."
            return
        }
        if (info.blockingError != null) {
            _castFeedback.value = true to info.blockingError
            return
        }
        val mode = _selectedMode.value ?: info.recommendedMode
        if (mode == null) {
            _castFeedback.value = true to "No compatible streaming mode available for this source."
            return
        }

        viewModelScope.launch {
            _isCastingBusy.value = true
            _castFeedback.value = null
            try {
                refreshWifiInfo()
                if (_phoneWifiIp.value == null) {
                    throw IOException("Phone is not connected to Wi-Fi. Connect both devices to the same Wi-Fi network.")
                }

                val streamSpec: StreamSourceSpec
                var isLive = info.isLive
                var effectiveSize = info.fileSizeBytes

                when (mode) {
                    StreamDeliveryMode.DIRECT_MPEG_TS -> {
                        streamSpec = if (info.isLocal) {
                            val uri = Uri.parse(info.sourceUri)
                            StreamSourceSpec.LocalDirect(
                                title = info.sourceLabel,
                                mode = mode,
                                mimeType = MpegTsAnalyzer.MIME_MPEG_TS,
                                totalSizeBytes = info.fileSizeBytes,
                                openStream = {
                                    app.contentResolver.openInputStream(uri)
                                        ?: throw IOException("Cannot open selected local file.")
                                }
                            )
                        } else {
                            StreamSourceSpec.RemoteProxy(
                                title = info.sourceLabel,
                                mode = mode,
                                mimeType = MpegTsAnalyzer.MIME_MPEG_TS,
                                remoteUrl = info.sourceUri
                            )
                        }
                    }

                    StreamDeliveryMode.MP4_REMUX_TO_TS -> {
                        if (!info.isLocal) {
                            throw IOException("MP4 → MPEG-TS live remux is supported for local Android files.")
                        }
                        val uri = Uri.parse(info.sourceUri)
                        effectiveSize = -1L
                        streamSpec = StreamSourceSpec.LocalMp4ToTs(
                            title = info.sourceLabel,
                            openSeekable = {
                                val pfd = app.contentResolver.openFileDescriptor(uri, "r")
                                    ?: throw IOException("Cannot open local MP4 file descriptor.")
                                val fis = FileInputStream(pfd.fileDescriptor)
                                FileChannelSource(fis.channel, Closeable {
                                    runCatching { fis.close() }
                                    runCatching { pfd.close() }
                                })
                            }
                        )
                    }

                    StreamDeliveryMode.HLS_REMUX_TO_TS -> {
                        val targetPlaylist = _selectedVariant.value?.url ?: info.sourceUri
                        // Validate the selected variant playlist before sending anything to receiver
                        val checked = withContext(Dispatchers.IO) {
                            hlsRemuxer.inspectPlaylist(targetPlaylist)
                        }
                        when (checked) {
                            is HlsInspectionResult.Unsupported -> throw IOException(checked.reason)
                            is HlsInspectionResult.Media -> {
                                isLive = !checked.playlist.isEndList
                            }
                            is HlsInspectionResult.Master -> {
                                // Server will auto-pick best compatible variant
                            }
                        }
                        effectiveSize = -1L
                        streamSpec = StreamSourceSpec.RemoteHlsToTs(
                            title = info.sourceLabel,
                            playlistUrl = targetPlaylist,
                            isLive = isLive
                        )
                    }

                    StreamDeliveryMode.DIRECT_MP4_PROXY -> {
                        streamSpec = if (info.isLocal) {
                            val uri = Uri.parse(info.sourceUri)
                            StreamSourceSpec.LocalDirect(
                                title = info.sourceLabel,
                                mode = mode,
                                mimeType = "video/mp4",
                                totalSizeBytes = info.fileSizeBytes,
                                openStream = {
                                    app.contentResolver.openInputStream(uri)
                                        ?: throw IOException("Cannot open selected local MP4.")
                                }
                            )
                        } else {
                            StreamSourceSpec.RemoteProxy(
                                title = info.sourceLabel,
                                mode = mode,
                                mimeType = "video/mp4",
                                remoteUrl = info.sourceUri
                            )
                        }
                    }
                }

                // Start foreground service & register stream on local HTTP server
                val lanStreamUrl = server.registerStream(streamSpec)
                StreamingService.start(
                    context = app,
                    title = info.sourceLabel,
                    subtitle = "${mode.label} (${streamSpec.mimeType})"
                )

                // Send to Forever Premium X via DLNA SetAVTransportURI + Play
                repo.updateActiveMediaInfo(
                    title = info.sourceLabel,
                    mimeType = streamSpec.mimeType,
                    isLive = isLive,
                    streamUri = lanStreamUrl
                )
                control.setAvTransportUri(
                    device = device,
                    uri = lanStreamUrl,
                    mimeType = streamSpec.mimeType,
                    title = info.sourceLabel,
                    isLive = isLive,
                    fileSizeBytes = effectiveSize,
                    durationMs = info.durationMs
                )
                control.play(device)
                _castFeedback.value = false to "Casting '${info.sourceLabel}' as ${streamSpec.mimeType}"
            } catch (e: Exception) {
                val msg = e.message ?: "Failed to start casting."
                repo.setPlaybackError(msg)
                _castFeedback.value = true to msg
            } finally {
                _isCastingBusy.value = false
            }
        }
    }

    /**
     * Optional official Google Cast playback for compatible direct/HLS media on Cast devices.
     */
    fun castCurrentSourceToGoogleCast() {
        val info = _inspection.value ?: return
        if (info.isLocal) {
            _castFeedback.value = true to "Use DLNA casting for local files, or supply a public URL for Google Cast."
            return
        }
        try {
            val session = CastContext.getSharedInstance(app).sessionManager.currentCastSession
            val remoteClient = session?.remoteMediaClient
            if (remoteClient == null) {
                _castFeedback.value = true to "Select a Google Cast device first using the Cast button."
                return
            }
            val mime = when (info.format) {
                ContainerFormat.HLS_PLAYLIST -> "application/x-mpegurl"
                ContainerFormat.MPEG_TS -> MpegTsAnalyzer.MIME_MPEG_TS
                else -> "video/mp4"
            }
            val targetUrl = _selectedVariant.value?.url ?: info.sourceUri
            val metadata = MediaMetadata(MediaMetadata.MEDIA_TYPE_MOVIE).apply {
                putString(MediaMetadata.KEY_TITLE, info.sourceLabel)
            }
            val mediaInfo = MediaInfo.Builder(targetUrl)
                .setStreamType(if (info.isLive) MediaInfo.STREAM_TYPE_LIVE else MediaInfo.STREAM_TYPE_BUFFERED)
                .setContentType(mime)
                .setMetadata(metadata)
                .build()
            remoteClient.load(MediaLoadRequestData.Builder().setMediaInfo(mediaInfo).build())
            _castFeedback.value = false to "Sent to Google Cast device."
        } catch (e: Exception) {
            _castFeedback.value = true to "Google Cast error: ${e.message ?: "unavailable"}"
        }
    }

    fun play() {
        val device = connectedDevice.value ?: return
        viewModelScope.launch {
            runCatching { control.play(device) }
                .onFailure { repo.setPlaybackError(it.message ?: "Play command failed") }
        }
    }

    fun pause() {
        val device = connectedDevice.value ?: return
        viewModelScope.launch {
            runCatching { control.pause(device) }
                .onFailure { repo.setPlaybackError(it.message ?: "Pause command failed") }
        }
    }

    fun stop() {
        val device = connectedDevice.value ?: return
        viewModelScope.launch {
            runCatching { control.stop(device) }
                .onFailure { repo.setPlaybackError(it.message ?: "Stop command failed") }
            server.clearActiveStream()
            StreamingService.stop(app)
        }
    }

    fun seekTo(positionMs: Long) {
        val device = connectedDevice.value ?: return
        viewModelScope.launch {
            runCatching { control.seek(device, positionMs) }
                .onFailure { repo.setPlaybackError(it.message ?: "Seek not supported for this stream") }
        }
    }

    fun setVolume(volume: Int) {
        val device = connectedDevice.value ?: return
        repo.setVolumeLocalOptimistic(volume)
        viewModelScope.launch {
            runCatching { control.setVolume(device, volume) }
        }
    }

    fun toggleMute() {
        val device = connectedDevice.value ?: return
        val newMuted = !playbackStatus.value.muted
        repo.setMutedLocalOptimistic(newMuted)
        viewModelScope.launch {
            runCatching { control.setMute(device, newMuted) }
        }
    }

    fun updateYouTubeInput(value: String) {
        _youtubeInput.value = value
        _youtubeRef.value = YouTubeUrlParser.parse(value)
    }

    fun checkConnectedReceiverDial() {
        viewModelScope.launch {
            _isCheckingDial.value = true
            _dialStatus.value = DialChecker.checkYouTubeDialSupport(connectedDevice.value)
            _isCheckingDial.value = false
        }
    }

    private fun checkGoogleCastAvailability() {
        runCatching {
            CastContext.getSharedInstance(app)
            _googleCastAvailable.value = true
        }.onFailure {
            _googleCastAvailable.value = false
        }
    }

    private fun analyzeLocalUri(uri: Uri): CastSourceInspection {
        var displayName = "Local Video"
        var sizeBytes = -1L
        app.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)
            ?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (nameIdx >= 0 && !cursor.isNull(nameIdx)) displayName = cursor.getString(nameIdx)
                    if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) sizeBytes = cursor.getLong(sizeIdx)
                }
            }

        val mime = app.contentResolver.getType(uri)
        val header = ByteArray(4096)
        val headerLen = runCatching {
            app.contentResolver.openInputStream(uri)?.use { it.read(header) } ?: 0
        }.getOrDefault(0)

        val format = MpegTsAnalyzer.detectContainerFormat(displayName, mime, header, headerLen)
        return when (format) {
            ContainerFormat.MPEG_TS -> CastSourceInspection(
                sourceLabel = displayName,
                sourceUri = uri.toString(),
                isLocal = true,
                format = format,
                recommendedMode = StreamDeliveryMode.DIRECT_MPEG_TS,
                availableModes = listOf(StreamDeliveryMode.DIRECT_MPEG_TS),
                fileSizeBytes = sizeBytes
            )

            ContainerFormat.MP4 -> {
                val mp4Info = runCatching {
                    val pfd = app.contentResolver.openFileDescriptor(uri, "r")
                        ?: throw IOException("Unable to open file")
                    val fis = FileInputStream(pfd.fileDescriptor)
                    FileChannelSource(fis.channel, Closeable {
                        runCatching { fis.close() }
                        runCatching { pfd.close() }
                    }).use { Mp4ToMpegTsRemuxer.inspect(it) }
                }.getOrNull()

                if (mp4Info != null && mp4Info.canRemuxToMpegTs) {
                    CastSourceInspection(
                        sourceLabel = displayName,
                        sourceUri = uri.toString(),
                        isLocal = true,
                        format = format,
                        recommendedMode = StreamDeliveryMode.MP4_REMUX_TO_TS,
                        availableModes = listOf(
                            StreamDeliveryMode.MP4_REMUX_TO_TS,
                            StreamDeliveryMode.DIRECT_MP4_PROXY
                        ),
                        durationMs = mp4Info.durationMs,
                        fileSizeBytes = sizeBytes,
                        compatibilityWarning = mp4Info.errorReason
                            ?: "Remuxes H.264/AAC to MPEG-TS (video/mp2t) for Forever Premium X. Live remux disables receiver seek."
                    )
                } else {
                    val reason = mp4Info?.errorReason
                        ?: "Could not inspect MP4 tracks for MPEG-TS remuxing."
                    CastSourceInspection(
                        sourceLabel = displayName,
                        sourceUri = uri.toString(),
                        isLocal = true,
                        format = format,
                        recommendedMode = StreamDeliveryMode.DIRECT_MP4_PROXY,
                        availableModes = listOf(StreamDeliveryMode.DIRECT_MP4_PROXY),
                        fileSizeBytes = sizeBytes,
                        compatibilityWarning = "$reason You can still try Direct MP4 fallback if your firmware supports it."
                    )
                }
            }

            ContainerFormat.MKV_WEBM, ContainerFormat.AVI, ContainerFormat.FLV -> CastSourceInspection(
                sourceLabel = displayName,
                sourceUri = uri.toString(),
                isLocal = true,
                format = format,
                fileSizeBytes = sizeBytes,
                blockingError = "${format.label} is not supported by MPEG-TS direct casting. " +
                    "Select an MPEG-TS (.ts) or H.264/AAC MP4 file."
            )

            ContainerFormat.HLS_PLAYLIST -> CastSourceInspection(
                sourceLabel = displayName,
                sourceUri = uri.toString(),
                isLocal = true,
                format = format,
                fileSizeBytes = sizeBytes,
                blockingError = "Local .m3u8 files cannot be sent directly to Forever Premium X. Use an online HLS URL or MPEG-TS file."
            )

            ContainerFormat.UNKNOWN -> CastSourceInspection(
                sourceLabel = displayName,
                sourceUri = uri.toString(),
                isLocal = true,
                format = format,
                fileSizeBytes = sizeBytes,
                blockingError = "Unrecognized video format ($displayName). Forever Premium X expects MPEG-TS (H.264/AAC)."
            )
        }
    }

    private fun analyzeRemoteUrl(url: String): CastSourceInspection {
        val label = url.substringBefore('?').substringAfterLast('/').ifBlank { "Online Stream" }
        var contentType: String? = null
        var contentLength = -1L
        val headBytes = ByteArray(4096)
        var headLen = 0
        var conn: HttpURLConnection? = null

        try {
            conn = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 6000
                readTimeout = 8000
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", HlsToMpegTsRemuxer.DEFAULT_USER_AGENT)
                setRequestProperty("Range", "bytes=0-4095")
            }
            val code = conn.responseCode
            if (code !in 200..299 && code != 206) {
                return CastSourceInspection(
                    sourceLabel = label,
                    sourceUri = url,
                    isLocal = false,
                    format = ContainerFormat.UNKNOWN,
                    blockingError = "Server returned HTTP $code for this URL."
                )
            }
            contentType = conn.contentType
            val cr = conn.getHeaderField("Content-Range")
            contentLength = when {
                cr != null && cr.contains('/') -> cr.substringAfter('/').toLongOrNull() ?: -1L
                code == 200 -> conn.contentLengthLong
                else -> -1L
            }
            conn.inputStream.use { input ->
                var filled = 0
                while (filled < headBytes.size) {
                    val n = input.read(headBytes, filled, headBytes.size - filled)
                    if (n <= 0) break
                    filled += n
                }
                headLen = filled
            }
        } catch (e: Exception) {
            return CastSourceInspection(
                sourceLabel = label,
                sourceUri = url,
                isLocal = false,
                format = ContainerFormat.UNKNOWN,
                blockingError = "Cannot reach URL: ${e.message ?: "network error"}"
            )
        } finally {
            runCatching { conn?.disconnect() }
        }

        val format = MpegTsAnalyzer.detectContainerFormat(url, contentType, headBytes, headLen)
        return when (format) {
            ContainerFormat.MPEG_TS -> CastSourceInspection(
                sourceLabel = label,
                sourceUri = url,
                isLocal = false,
                format = format,
                recommendedMode = StreamDeliveryMode.DIRECT_MPEG_TS,
                availableModes = listOf(StreamDeliveryMode.DIRECT_MPEG_TS),
                fileSizeBytes = contentLength,
                compatibilityWarning = if (url.startsWith("https://", ignoreCase = true)) {
                    "HTTPS stream will be proxied over plain HTTP by your phone for receiver compatibility."
                } else null
            )

            ContainerFormat.HLS_PLAYLIST -> {
                val parsed = runCatching { hlsRemuxer.inspectPlaylist(url) }.getOrElse {
                    return CastSourceInspection(
                        sourceLabel = label,
                        sourceUri = url,
                        isLocal = false,
                        format = format,
                        blockingError = "Failed to load HLS playlist: ${it.message ?: "error"}"
                    )
                }
                when (parsed) {
                    is HlsInspectionResult.Master -> {
                        val best = parsed.variants.firstOrNull { it.isFullyCompatible }
                            ?: parsed.variants.first()
                        CastSourceInspection(
                            sourceLabel = label,
                            sourceUri = url,
                            isLocal = false,
                            format = format,
                            recommendedMode = StreamDeliveryMode.HLS_REMUX_TO_TS,
                            availableModes = listOf(StreamDeliveryMode.HLS_REMUX_TO_TS),
                            hlsVariants = parsed.variants,
                            selectedVariant = best,
                            compatibilityWarning = if (!best.isFullyCompatible) {
                                best.compatibilityNote
                            } else {
                                "M3U8 will NEVER be sent directly. Segments will be remuxed into continuous MPEG-TS (video/mp2t)."
                            }
                        )
                    }
                    is HlsInspectionResult.Media -> {
                        CastSourceInspection(
                            sourceLabel = label,
                            sourceUri = url,
                            isLocal = false,
                            format = format,
                            recommendedMode = StreamDeliveryMode.HLS_REMUX_TO_TS,
                            availableModes = listOf(StreamDeliveryMode.HLS_REMUX_TO_TS),
                            isLive = !parsed.playlist.isEndList,
                            compatibilityWarning = "Unencrypted MPEG-TS HLS (${parsed.playlist.segments.size} segments${if (!parsed.playlist.isEndList) ", Live" else ", VOD"}). Will stream as video/mp2t."
                        )
                    }
                    is HlsInspectionResult.Unsupported -> CastSourceInspection(
                        sourceLabel = label,
                        sourceUri = url,
                        isLocal = false,
                        format = format,
                        blockingError = parsed.reason
                    )
                }
            }

            ContainerFormat.MP4 -> CastSourceInspection(
                sourceLabel = label,
                sourceUri = url,
                isLocal = false,
                format = format,
                recommendedMode = StreamDeliveryMode.DIRECT_MP4_PROXY,
                availableModes = listOf(StreamDeliveryMode.DIRECT_MP4_PROXY),
                fileSizeBytes = contentLength,
                compatibilityWarning = "Remote MP4 detected. Forever Premium X prefers MPEG-TS; direct MP4 proxy will be attempted over LAN HTTP."
            )

            else -> CastSourceInspection(
                sourceLabel = label,
                sourceUri = url,
                isLocal = false,
                format = format,
                blockingError = "Unsupported format (${format.label}). Content-Type: ${contentType ?: "unknown"}. " +
                    "Forever Premium X requires MPEG-TS (video/mp2t) or compatible unencrypted HLS MPEG-TS segments."
            )
        }
    }

    override fun onCleared() {
        super.onCleared()
    }
}
