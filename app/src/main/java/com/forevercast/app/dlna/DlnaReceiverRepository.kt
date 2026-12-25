package com.forevercast.app.dlna

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import com.forevercast.app.model.ConnectionState
import com.forevercast.app.model.DlnaDevice
import com.forevercast.app.model.PlaybackStatus
import com.forevercast.app.model.TransportState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Coordinates SSDP discovery, connection lifecycle, persistence, Wi-Fi auto-reconnect,
 * and live playback status polling for the selected DLNA receiver.
 */
class DlnaReceiverRepository(context: Context) {

    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val ssdpDiscovery = SsdpDiscovery(appContext)
    val controlClient = DlnaControlClient()

    private val _devices = MutableStateFlow<List<DlnaDevice>>(emptyList())
    val devices: StateFlow<List<DlnaDevice>> = _devices.asStateFlow()

    private val _isScanning = MutableStateFlow(false)
    val isScanning: StateFlow<Boolean> = _isScanning.asStateFlow()

    private val _connectedDevice = MutableStateFlow<DlnaDevice?>(null)
    val connectedDevice: StateFlow<DlnaDevice?> = _connectedDevice.asStateFlow()

    private val _connectionState = MutableStateFlow(ConnectionState.DISCONNECTED)
    val connectionState: StateFlow<ConnectionState> = _connectionState.asStateFlow()

    private val _connectionMessage = MutableStateFlow<String?>(null)
    val connectionMessage: StateFlow<String?> = _connectionMessage.asStateFlow()

    private val _autoReconnectEnabled = MutableStateFlow(prefs.getBoolean(KEY_AUTO_RECONNECT, true))
    val autoReconnectEnabled: StateFlow<Boolean> = _autoReconnectEnabled.asStateFlow()

    private val _playbackStatus = MutableStateFlow(PlaybackStatus())
    val playbackStatus: StateFlow<PlaybackStatus> = _playbackStatus.asStateFlow()

    private var scanJob: Job? = null
    private var pollJob: Job? = null
    private var reconnectJob: Job? = null
    private var manuallyDisconnected = false
    private var networkCallbackRegistered = false

    private val connectivityManager =
        appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            if (_autoReconnectEnabled.value && !manuallyDisconnected && _connectedDevice.value == null) {
                attemptAutoReconnect()
            }
        }

        override fun onLost(network: Network) {
            if (_connectionState.value == ConnectionState.CONNECTED) {
                _connectionState.value = if (_autoReconnectEnabled.value) {
                    ConnectionState.RECONNECTING
                } else {
                    ConnectionState.DISCONNECTED
                }
                _connectionMessage.value = "Wi-Fi connection lost"
            }
        }
    }

    init {
        registerNetworkCallback()
        if (_autoReconnectEnabled.value && hasSavedDevice()) {
            attemptAutoReconnect()
        }
    }

    fun startDiscovery(timeoutMs: Long = 4500L) {
        if (_isScanning.value) return
        scanJob?.cancel()
        scanJob = scope.launch {
            _isScanning.value = true
            try {
                val found = ssdpDiscovery.discover(timeoutMs = timeoutMs) { liveDevice ->
                    upsertDevice(liveDevice)
                }
                _devices.update { existing ->
                    val map = linkedMapOf<String, DlnaDevice>()
                    for (d in found) map[d.udn] = d
                    for (d in existing) {
                        if (!map.containsKey(d.udn)) map[d.udn] = d
                    }
                    sortDevices(map.values.toList())
                }
            } finally {
                _isScanning.value = false
            }
        }
    }

    fun stopDiscovery() {
        scanJob?.cancel()
        _isScanning.value = false
    }

    fun connect(device: DlnaDevice) {
        manuallyDisconnected = false
        reconnectJob?.cancel()
        scope.launch {
            _connectionState.value = ConnectionState.CONNECTING
            _connectionMessage.value = "Connecting to ${device.friendlyName}..."
            try {
                // Verify AVTransport responds right now (real live connection check)
                val info = controlClient.getTransportInfo(device)
                val supportsTs = controlClient.checkMpegTsSupport(device)
                val vol = controlClient.getVolume(device)
                val verified = device.copy(
                    supportsMpegTsProtocol = supportsTs,
                    lastSeenMs = System.currentTimeMillis()
                )
                upsertDevice(verified)
                saveLastDevice(verified)
                _connectedDevice.value = verified
                _connectionState.value = ConnectionState.CONNECTED
                _connectionMessage.value = when (supportsTs) {
                    true -> "Connected • MPEG-TS (video/mp2t) advertised"
                    false -> "Connected • Receiver did not explicitly list video/mp2t"
                    null -> "Connected"
                }
                _playbackStatus.update {
                    it.copy(
                        transportState = info.state,
                        transportStatus = info.status,
                        volume = vol,
                        lastError = null
                    )
                }
                startPolling()
            } catch (e: Exception) {
                _connectionState.value = ConnectionState.ERROR
                _connectionMessage.value = "Connection failed: ${e.message ?: "Receiver unreachable"}"
            }
        }
    }

    fun connectManualIp(ipOrUrl: String, onResult: (Boolean, String) -> Unit) {
        scope.launch {
            _connectionState.value = ConnectionState.CONNECTING
            _connectionMessage.value = "Probing $ipOrUrl..."
            val device = ssdpDiscovery.probeManualIp(ipOrUrl)
            if (device != null) {
                upsertDevice(device)
                connect(device)
                onResult(true, "Found ${device.friendlyName} (${device.ipAddress})")
            } else {
                _connectionState.value = if (_connectedDevice.value != null) {
                    ConnectionState.CONNECTED
                } else {
                    ConnectionState.DISCONNECTED
                }
                val msg = "No UPnP/DLNA MediaRenderer found at $ipOrUrl. Confirm the receiver is on the same Wi-Fi and DLNA/DMR is enabled."
                _connectionMessage.value = msg
                onResult(false, msg)
            }
        }
    }

    fun disconnect(clearSaved: Boolean = false) {
        manuallyDisconnected = true
        reconnectJob?.cancel()
        pollJob?.cancel()
        _connectedDevice.value = null
        _connectionState.value = ConnectionState.DISCONNECTED
        _connectionMessage.value = "Disconnected"
        _playbackStatus.value = PlaybackStatus()
        if (clearSaved) {
            prefs.edit().remove(KEY_LAST_UDN).remove(KEY_LAST_DESC_URL).remove(KEY_LAST_NAME).apply()
        }
    }

    fun setAutoReconnect(enabled: Boolean) {
        _autoReconnectEnabled.value = enabled
        prefs.edit().putBoolean(KEY_AUTO_RECONNECT, enabled).apply()
        if (enabled && _connectedDevice.value == null && !manuallyDisconnected && hasSavedDevice()) {
            attemptAutoReconnect()
        }
    }

    fun attemptAutoReconnect() {
        val savedDescUrl = prefs.getString(KEY_LAST_DESC_URL, null)
        val savedUdn = prefs.getString(KEY_LAST_UDN, null)
        val savedName = prefs.getString(KEY_LAST_NAME, "Saved Receiver")
        if (savedDescUrl.isNullOrBlank() && savedUdn.isNullOrBlank()) return
        if (reconnectJob?.isActive == true) return

        reconnectJob = scope.launch {
            _connectionState.value = ConnectionState.RECONNECTING
            _connectionMessage.value = "Reconnecting to $savedName..."

            val backoffDelays = listOf(0L, 2500L, 5000L, 10000L)
            for (waitMs in backoffDelays) {
                if (!isActive || manuallyDisconnected || !_autoReconnectEnabled.value) return@launch
                if (waitMs > 0L) delay(waitMs)

                // 1) Try saved description URL directly (fast path when DHCP IP didn't change)
                if (!savedDescUrl.isNullOrBlank()) {
                    val direct = ssdpDiscovery.fetchDevice(savedDescUrl)
                    if (direct != null) {
                        upsertDevice(direct)
                        connect(direct)
                        return@launch
                    }
                }

                // 2) Fallback: SSDP search matching saved UDN (handles DHCP IP change)
                val found = ssdpDiscovery.discover(timeoutMs = 3500L) { upsertDevice(it) }
                val match = found.firstOrNull { savedUdn != null && it.udn == savedUdn }
                    ?: found.firstOrNull { it.friendlyName == savedName }
                if (match != null) {
                    connect(match)
                    return@launch
                }
            }

            if (_connectedDevice.value == null) {
                _connectionState.value = ConnectionState.DISCONNECTED
                _connectionMessage.value = "Receiver offline ($savedName)"
            }
        }
    }

    fun updateActiveMediaInfo(title: String, mimeType: String, isLive: Boolean, streamUri: String) {
        _playbackStatus.update {
            it.copy(
                activeTitle = title,
                activeMimeType = mimeType,
                isLive = isLive,
                activeUri = streamUri,
                lastError = null
            )
        }
    }

    fun setPlaybackError(error: String?) {
        _playbackStatus.update { it.copy(lastError = error) }
    }

    fun refreshVolume() {
        val device = _connectedDevice.value ?: return
        scope.launch {
            val vol = controlClient.getVolume(device)
            if (vol != null) {
                _playbackStatus.update { it.copy(volume = vol) }
            }
        }
    }

    fun setVolumeLocalOptimistic(volume: Int) {
        _playbackStatus.update { it.copy(volume = volume.coerceIn(0, 100)) }
    }

    fun setMutedLocalOptimistic(muted: Boolean) {
        _playbackStatus.update { it.copy(muted = muted) }
    }

    private fun startPolling() {
        pollJob?.cancel()
        pollJob = scope.launch {
            var consecutiveFailures = 0
            while (isActive) {
                val device = _connectedDevice.value ?: break
                try {
                    val transport = controlClient.getTransportInfo(device)
                    val pos = runCatching { controlClient.getPositionInfo(device) }.getOrNull()
                    consecutiveFailures = 0
                    if (_connectionState.value != ConnectionState.CONNECTED) {
                        _connectionState.value = ConnectionState.CONNECTED
                        _connectionMessage.value = "Reconnected"
                    }
                    _playbackStatus.update { prev ->
                        prev.copy(
                            transportState = transport.state,
                            transportStatus = transport.status,
                            positionMs = pos?.relTimeMs ?: prev.positionMs,
                            durationMs = if ((pos?.trackDurationMs ?: 0L) > 0L) {
                                pos!!.trackDurationMs
                            } else {
                                prev.durationMs
                            },
                            activeUri = pos?.trackUri?.takeIf { it.isNotBlank() } ?: prev.activeUri
                        )
                    }
                } catch (_: Exception) {
                    consecutiveFailures++
                    if (consecutiveFailures >= 3) {
                        _connectionState.value = if (_autoReconnectEnabled.value) {
                            ConnectionState.RECONNECTING
                        } else {
                            ConnectionState.ERROR
                        }
                        _connectionMessage.value = "Lost contact with ${device.friendlyName}"
                        _playbackStatus.update { it.copy(transportState = TransportState.UNKNOWN) }
                        if (_autoReconnectEnabled.value && !manuallyDisconnected) {
                            _connectedDevice.value = null
                            attemptAutoReconnect()
                            break
                        }
                    }
                }
                delay(1500L)
            }
        }
    }

    private fun upsertDevice(device: DlnaDevice) {
        _devices.update { current ->
            val map = linkedMapOf<String, DlnaDevice>()
            for (d in current) map[d.udn] = d
            val existing = map[device.udn]
            map[device.udn] = if (existing != null) {
                device.copy(
                    dialApplicationUrl = device.dialApplicationUrl ?: existing.dialApplicationUrl,
                    supportsMpegTsProtocol = device.supportsMpegTsProtocol ?: existing.supportsMpegTsProtocol
                )
            } else {
                device
            }
            sortDevices(map.values.toList())
        }
    }

    private fun sortDevices(list: List<DlnaDevice>): List<DlnaDevice> =
        list.sortedWith(
            compareByDescending<DlnaDevice> { it.isForeverHint }
                .thenBy { it.friendlyName.lowercase() }
        )

    private fun hasSavedDevice(): Boolean =
        !prefs.getString(KEY_LAST_DESC_URL, null).isNullOrBlank() ||
            !prefs.getString(KEY_LAST_UDN, null).isNullOrBlank()

    private fun saveLastDevice(device: DlnaDevice) {
        prefs.edit()
            .putString(KEY_LAST_UDN, device.udn)
            .putString(KEY_LAST_DESC_URL, device.descriptionUrl)
            .putString(KEY_LAST_NAME, device.friendlyName)
            .apply()
    }

    private fun registerNetworkCallback() {
        if (networkCallbackRegistered) return
        runCatching {
            val request = NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .addTransportType(NetworkCapabilities.TRANSPORT_ETHERNET)
                .build()
            connectivityManager?.registerNetworkCallback(request, networkCallback)
            networkCallbackRegistered = true
        }
    }

    fun release() {
        scanJob?.cancel()
        pollJob?.cancel()
        reconnectJob?.cancel()
        if (networkCallbackRegistered) {
            runCatching { connectivityManager?.unregisterNetworkCallback(networkCallback) }
            networkCallbackRegistered = false
        }
    }

    companion object {
        private const val PREFS_NAME = "forever_cast_prefs"
        private const val KEY_AUTO_RECONNECT = "auto_reconnect"
        private const val KEY_LAST_UDN = "last_udn"
        private const val KEY_LAST_DESC_URL = "last_desc_url"
        private const val KEY_LAST_NAME = "last_name"
    }
}
