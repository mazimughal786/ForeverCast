package com.forevercast.app.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Cast
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.PlayCircleOutline
import androidx.compose.material.icons.rounded.Router
import androidx.compose.material.icons.rounded.SmartDisplay
import androidx.compose.material.icons.rounded.Tv
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import com.forevercast.app.model.ConnectionState
import com.forevercast.app.model.DlnaDevice
import com.forevercast.app.model.PlaybackStatus
import com.forevercast.app.model.StreamServerStatus
import com.forevercast.app.ui.components.BannerKind
import com.forevercast.app.ui.components.InfoBanner
import com.forevercast.app.ui.components.PlaybackControlsCard
import com.forevercast.app.ui.components.StatusPill
import com.forevercast.app.ui.components.connectionStateVisuals
import com.forevercast.app.ui.theme.AccentCyan
import com.forevercast.app.ui.theme.AccentCyanContainer
import com.forevercast.app.ui.theme.BorderSubtle
import com.forevercast.app.ui.theme.CardSurface
import com.forevercast.app.ui.theme.ElevatedSurface
import com.forevercast.app.ui.theme.TextPrimary
import com.forevercast.app.ui.theme.TextSecondary

@Composable
fun HomeScreen(
    connectedDevice: DlnaDevice?,
    connectionState: ConnectionState,
    connectionMessage: String?,
    phoneWifiIp: String?,
    playback: PlaybackStatus,
    serverStatus: StreamServerStatus,
    onOpenReceivers: () -> Unit,
    onOpenCast: () -> Unit,
    onOpenYouTube: () -> Unit,
    onDisconnect: () -> Unit,
    onPlay: () -> Unit,
    onPause: () -> Unit,
    onStop: () -> Unit,
    onSeek: (Long) -> Unit,
    onVolumeChange: (Int) -> Unit,
    onToggleMute: () -> Unit
) {
    val (stateLabel, stateColor) = connectionStateVisuals(connectionState)
    val isConnected = connectionState == ConnectionState.CONNECTED && connectedDevice != null

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Header
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column {
                Text(text = "ForeverCast", style = MaterialTheme.typography.headlineSmall)
                Text(
                    text = "Universal DLNA & MPEG-TS Casting",
                    style = MaterialTheme.typography.bodySmall
                )
            }
            StatusPill(label = stateLabel, color = stateColor)
        }

        if (phoneWifiIp == null) {
            InfoBanner(
                message = "No Wi-Fi IPv4 address detected. Connect your Android phone and Forever Premium X to the same Wi-Fi network.",
                kind = BannerKind.WARNING
            )
        }

        // Connection Status Card
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(18.dp),
            colors = CardDefaults.cardColors(containerColor = CardSurface),
            border = BorderStroke(1.dp, if (isConnected) AccentCyan.copy(alpha = 0.4f) else BorderSubtle)
        ) {
            Column(modifier = Modifier.padding(16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = if (isConnected) AccentCyanContainer else ElevatedSurface,
                        modifier = Modifier.size(46.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Tv,
                            contentDescription = null,
                            tint = if (isConnected) AccentCyan else TextSecondary,
                            modifier = Modifier.padding(11.dp)
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = connectedDevice?.friendlyName ?: "No receiver connected",
                            style = MaterialTheme.typography.titleMedium
                        )
                        Text(
                            text = if (connectedDevice != null) {
                                connectedDevice.displaySubtitle
                            } else {
                                "Tap Connect Receiver to scan your Wi-Fi"
                            },
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                }

                if (!connectionMessage.isNullOrBlank()) {
                    Spacer(Modifier.height(10.dp))
                    Text(text = connectionMessage, style = MaterialTheme.typography.bodySmall)
                }

                if (serverStatus.isRunning && phoneWifiIp != null) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = "HTTP Server: http://$phoneWifiIp:${serverStatus.port} • ${if (serverStatus.activeClients > 0) "${serverStatus.activeClients} active" else "standby"}",
                        style = MaterialTheme.typography.bodySmall,
                        color = AccentCyan.copy(alpha = 0.85f)
                    )
                }

                Spacer(Modifier.height(14.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(
                        onClick = onOpenReceivers,
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = AccentCyan,
                            contentColor = Color(0xFF002026)
                        )
                    ) {
                        Icon(Icons.Rounded.Router, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(if (isConnected) "Change Receiver" else "Connect Receiver")
                    }
                    if (isConnected) {
                        OutlinedButton(
                            onClick = onDisconnect,
                            shape = RoundedCornerShape(12.dp),
                            border = BorderStroke(1.dp, BorderSubtle)
                        ) {
                            Text("Disconnect", color = TextPrimary)
                        }
                    }
                }
            }
        }

        // Quick Navigation Actions
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            QuickActionCard(
                title = "Cast Videos",
                subtitle = "Local TS / MP4 / HLS",
                icon = Icons.Rounded.Cast,
                accent = AccentCyan,
                onClick = onOpenCast,
                modifier = Modifier.weight(1f)
            )
            QuickActionCard(
                title = "YouTube",
                subtitle = "Cast & Open App",
                icon = Icons.Rounded.SmartDisplay,
                accent = Color(0xFFF87171),
                onClick = onOpenYouTube,
                modifier = Modifier.weight(1f)
            )
        }

        // Playback Controls
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(top = 4.dp)
        ) {
            Icon(
                imageVector = Icons.Rounded.PlayCircleOutline,
                contentDescription = null,
                tint = AccentCyan,
                modifier = Modifier.size(18.dp)
            )
            Spacer(Modifier.width(6.dp))
            Text(text = "Playback Controls", style = MaterialTheme.typography.titleSmall)
        }

        PlaybackControlsCard(
            playback = playback,
            connected = isConnected,
            bytesServed = serverStatus.bytesServed,
            onPlay = onPlay,
            onPause = onPause,
            onStop = onStop,
            onSeek = onSeek,
            onVolumeChange = onVolumeChange,
            onToggleMute = onToggleMute
        )

        // MPEG-TS Priority Note
        InfoBanner(
            message = "MPEG-TS Priority: HLS (.m3u8) playlists are never sent directly to Forever Premium X. Unencrypted MPEG-TS segments and local H.264/AAC MP4 files are delivered as continuous video/mp2t.",
            kind = BannerKind.INFO
        )
    }
}

@Composable
private fun QuickActionCard(
    title: String,
    subtitle: String,
    icon: ImageVector,
    accent: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Card(
        modifier = modifier.clickable(onClick = onClick),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = CardSurface),
        border = BorderStroke(1.dp, BorderSubtle)
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = accent.copy(alpha = 0.14f),
                    modifier = Modifier.size(38.dp)
                ) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = accent,
                        modifier = Modifier.padding(8.dp)
                    )
                }
                Icon(
                    imageVector = Icons.Rounded.ChevronRight,
                    contentDescription = null,
                    tint = TextSecondary,
                    modifier = Modifier.size(20.dp)
                )
            }
            Spacer(Modifier.height(12.dp))
            Text(text = title, style = MaterialTheme.typography.titleMedium)
            Text(text = subtitle, style = MaterialTheme.typography.bodySmall)
        }
    }
}
