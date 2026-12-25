package com.forevercast.app

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Cast
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Router
import androidx.compose.material.icons.rounded.SmartDisplay
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.forevercast.app.ui.screens.CastVideosScreen
import com.forevercast.app.ui.screens.HomeScreen
import com.forevercast.app.ui.screens.ReceiversScreen
import com.forevercast.app.ui.screens.YouTubeScreen
import com.forevercast.app.ui.theme.AccentCyan
import com.forevercast.app.ui.theme.AccentCyanContainer
import com.forevercast.app.ui.theme.CardSurface
import com.forevercast.app.ui.theme.ForeverCastTheme
import com.forevercast.app.ui.theme.ObsidianBg
import com.forevercast.app.ui.theme.TextSecondary
import com.forevercast.app.vm.AppTab
import com.forevercast.app.vm.MainViewModel

/**
 * Extends AppCompatActivity so Google Cast's official MediaRouteButton renders reliably.
 */
class MainActivity : AppCompatActivity() {

    private val viewModel: MainViewModel by viewModels()

    private val notificationPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { _ -> }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestNotificationPermissionIfNeeded()
        viewModel.handleIncomingIntent(intent)

        setContent {
            ForeverCastTheme {
                val tab by viewModel.selectedTab.collectAsStateWithLifecycle()
                val devices by viewModel.devices.collectAsStateWithLifecycle()
                val isScanning by viewModel.isScanning.collectAsStateWithLifecycle()
                val connectedDevice by viewModel.connectedDevice.collectAsStateWithLifecycle()
                val connectionState by viewModel.connectionState.collectAsStateWithLifecycle()
                val connectionMessage by viewModel.connectionMessage.collectAsStateWithLifecycle()
                val autoReconnect by viewModel.autoReconnectEnabled.collectAsStateWithLifecycle()
                val playback by viewModel.playbackStatus.collectAsStateWithLifecycle()
                val serverStatus by viewModel.serverStatus.collectAsStateWithLifecycle()
                val phoneWifiIp by viewModel.phoneWifiIp.collectAsStateWithLifecycle()

                val urlInput by viewModel.urlInput.collectAsStateWithLifecycle()
                val isInspecting by viewModel.isInspecting.collectAsStateWithLifecycle()
                val isCastingBusy by viewModel.isCastingBusy.collectAsStateWithLifecycle()
                val inspection by viewModel.inspection.collectAsStateWithLifecycle()
                val selectedMode by viewModel.selectedMode.collectAsStateWithLifecycle()
                val selectedVariant by viewModel.selectedVariant.collectAsStateWithLifecycle()
                val castFeedback by viewModel.castFeedback.collectAsStateWithLifecycle()
                val previewUrl by viewModel.previewUrl.collectAsStateWithLifecycle()

                val youtubeInput by viewModel.youtubeInput.collectAsStateWithLifecycle()
                val youtubeRef by viewModel.youtubeRef.collectAsStateWithLifecycle()
                val dialStatus by viewModel.dialStatus.collectAsStateWithLifecycle()
                val isCheckingDial by viewModel.isCheckingDial.collectAsStateWithLifecycle()
                val googleCastAvailable by viewModel.googleCastAvailable.collectAsStateWithLifecycle()

                Scaffold(
                    containerColor = ObsidianBg,
                    bottomBar = {
                        NavigationBar(containerColor = CardSurface) {
                            AppTab.entries.forEach { item ->
                                val icon: ImageVector = when (item) {
                                    AppTab.HOME -> Icons.Rounded.Home
                                    AppTab.RECEIVERS -> Icons.Rounded.Router
                                    AppTab.CAST -> Icons.Rounded.Cast
                                    AppTab.YOUTUBE -> Icons.Rounded.SmartDisplay
                                }
                                NavigationBarItem(
                                    selected = tab == item,
                                    onClick = { viewModel.selectTab(item) },
                                    icon = { Icon(icon, contentDescription = item.label) },
                                    label = { Text(item.label) },
                                    colors = NavigationBarItemDefaults.colors(
                                        selectedIconColor = AccentCyan,
                                        selectedTextColor = AccentCyan,
                                        indicatorColor = AccentCyanContainer,
                                        unselectedIconColor = TextSecondary,
                                        unselectedTextColor = TextSecondary
                                    )
                                )
                            }
                        }
                    }
                ) { padding ->
                    Box(modifier = Modifier.padding(padding)) {
                        when (tab) {
                            AppTab.HOME -> HomeScreen(
                                connectedDevice = connectedDevice,
                                connectionState = connectionState,
                                connectionMessage = connectionMessage,
                                phoneWifiIp = phoneWifiIp,
                                playback = playback,
                                serverStatus = serverStatus,
                                onOpenReceivers = { viewModel.selectTab(AppTab.RECEIVERS) },
                                onOpenCast = { viewModel.selectTab(AppTab.CAST) },
                                onOpenYouTube = { viewModel.selectTab(AppTab.YOUTUBE) },
                                onDisconnect = viewModel::disconnectReceiver,
                                onPlay = viewModel::play,
                                onPause = viewModel::pause,
                                onStop = viewModel::stop,
                                onSeek = viewModel::seekTo,
                                onVolumeChange = viewModel::setVolume,
                                onToggleMute = viewModel::toggleMute
                            )

                            AppTab.RECEIVERS -> ReceiversScreen(
                                devices = devices,
                                isScanning = isScanning,
                                connectedDevice = connectedDevice,
                                connectionState = connectionState,
                                connectionMessage = connectionMessage,
                                autoReconnect = autoReconnect,
                                phoneWifiIp = phoneWifiIp,
                                onScan = viewModel::startDiscovery,
                                onConnect = viewModel::connectReceiver,
                                onDisconnect = viewModel::disconnectReceiver,
                                onToggleAutoReconnect = viewModel::setAutoReconnect,
                                onConnectManualIp = viewModel::connectManualIp
                            )

                            AppTab.CAST -> CastVideosScreen(
                                connectedDevice = connectedDevice,
                                urlInput = urlInput,
                                isInspecting = isInspecting,
                                isCastingBusy = isCastingBusy,
                                inspection = inspection,
                                selectedMode = selectedMode,
                                selectedVariant = selectedVariant,
                                feedback = castFeedback,
                                previewUrl = previewUrl,
                                onUrlChange = viewModel::updateUrlInput,
                                onInspectUrl = viewModel::inspectRemoteUrl,
                                onPickLocalUri = viewModel::inspectLocalUri,
                                onSelectMode = viewModel::updateSelectedMode,
                                onSelectVariant = viewModel::updateSelectedVariant,
                                onCast = viewModel::castCurrentSource,
                                onTogglePreview = viewModel::togglePreview
                            )

                            AppTab.YOUTUBE -> YouTubeScreen(
                                youtubeInput = youtubeInput,
                                youtubeRef = youtubeRef,
                                connectedDevice = connectedDevice,
                                dialStatus = dialStatus,
                                isCheckingDial = isCheckingDial,
                                googleCastAvailable = googleCastAvailable,
                                onInputChange = viewModel::updateYouTubeInput,
                                onCheckDial = viewModel::checkConnectedReceiverDial
                            )
                        }
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        viewModel.handleIncomingIntent(intent)
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }
}
