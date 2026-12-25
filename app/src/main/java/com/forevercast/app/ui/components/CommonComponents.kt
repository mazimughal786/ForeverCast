package com.forevercast.app.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.VolumeOff
import androidx.compose.material.icons.rounded.VolumeUp
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.forevercast.app.model.ConnectionState
import com.forevercast.app.model.PlaybackStatus
import com.forevercast.app.model.TransportState
import com.forevercast.app.network.NetworkUtils
import com.forevercast.app.ui.theme.AccentCyan
import com.forevercast.app.ui.theme.AccentCyanContainer
import com.forevercast.app.ui.theme.BorderSubtle
import com.forevercast.app.ui.theme.CardSurface
import com.forevercast.app.ui.theme.ElevatedSurface
import com.forevercast.app.ui.theme.StatusAmber
import com.forevercast.app.ui.theme.StatusGreen
import com.forevercast.app.ui.theme.StatusRed
import com.forevercast.app.ui.theme.TextPrimary
import com.forevercast.app.ui.theme.TextSecondary

@Composable
fun StatusPill(label: String, color: Color, modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(999.dp),
        color = color.copy(alpha = 0.14f),
        border = BorderStroke(1.dp, color.copy(alpha = 0.35f))
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(color)
            )
            Spacer(Modifier.width(6.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = color,
                maxLines = 1
            )
        }
    }
}

@Composable
fun InfoBanner(
    message: String,
    kind: BannerKind = BannerKind.INFO,
    modifier: Modifier = Modifier
) {
    val (color, icon) = when (kind) {
        BannerKind.ERROR -> StatusRed to Icons.Rounded.ErrorOutline
        BannerKind.WARNING -> StatusAmber to Icons.Rounded.WarningAmber
        BannerKind.SUCCESS -> StatusGreen to Icons.Rounded.Info
        BannerKind.INFO -> AccentCyan to Icons.Rounded.Info
    }
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = color.copy(alpha = 0.10f),
        border = BorderStroke(1.dp, color.copy(alpha = 0.30f))
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            verticalAlignment = Alignment.Top
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = color,
                modifier = Modifier.size(18.dp).padding(top = 1.dp)
            )
            Spacer(Modifier.width(10.dp))
            Text(
                text = message,
                style = MaterialTheme.typography.bodySmall.copy(color = TextPrimary)
            )
        }
    }
}

enum class BannerKind { INFO, WARNING, ERROR, SUCCESS }

fun connectionStateVisuals(state: ConnectionState): Pair<String, Color> = when (state) {
    ConnectionState.CONNECTED -> "Connected" to StatusGreen
    ConnectionState.CONNECTING -> "Connecting" to AccentCyan
    ConnectionState.RECONNECTING -> "Reconnecting" to StatusAmber
    ConnectionState.ERROR -> "Error" to StatusRed
    ConnectionState.DISCONNECTED -> "Disconnected" to TextSecondary
}

fun transportStateLabel(state: TransportState): String = when (state) {
    TransportState.PLAYING -> "Playing"
    TransportState.PAUSED_PLAYBACK -> "Paused"
    TransportState.TRANSITIONING -> "Buffering…"
    TransportState.STOPPED -> "Stopped"
    TransportState.NO_MEDIA_PRESENT -> "Idle"
    TransportState.UNKNOWN -> "Ready"
}

@Composable
fun PlaybackControlsCard(
    playback: PlaybackStatus,
    connected: Boolean,
    bytesServed: Long,
    onPlay: () -> Unit,
    onPause: () -> Unit,
    onStop: () -> Unit,
    onSeek: (Long) -> Unit,
    onVolumeChange: (Int) -> Unit,
    onToggleMute: () -> Unit,
    modifier: Modifier = Modifier
) {
    var draggingSeek by remember { mutableStateOf(false) }
    var dragFraction by remember { mutableFloatStateOf(0f) }

    val durationMs = playback.durationMs
    val canSeek = connected && !playback.isLive && durationMs > 0L
    val serverFraction = if (durationMs > 0L) {
        (playback.positionMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
    } else 0f
    val sliderFraction = if (draggingSeek) dragFraction else serverFraction

    Card(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = CardSurface),
        border = BorderStroke(1.dp, BorderSubtle)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = playback.activeTitle.ifBlank { "No active stream" },
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(Modifier.height(2.dp))
                    val meta = buildList {
                        add(transportStateLabel(playback.transportState))
                        if (playback.activeMimeType.isNotBlank()) add(playback.activeMimeType)
                        if (playback.isLive) add("LIVE")
                        if (bytesServed > 0L) add("${NetworkUtils.formatBytes(bytesServed)} sent")
                    }.joinToString(" • ")
                    Text(text = meta, style = MaterialTheme.typography.bodySmall)
                }

                if (playback.activeMimeType == "video/mp2t") {
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = AccentCyanContainer
                    ) {
                        Text(
                            text = "MPEG-TS",
                            style = MaterialTheme.typography.labelMedium,
                            color = AccentCyan,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                        )
                    }
                }
            }

            if (playback.lastError != null) {
                Spacer(Modifier.height(10.dp))
                InfoBanner(message = playback.lastError, kind = BannerKind.ERROR)
            }

            Spacer(Modifier.height(12.dp))

            // Seek slider
            Slider(
                value = sliderFraction,
                onValueChange = {
                    if (canSeek) {
                        draggingSeek = true
                        dragFraction = it
                    }
                },
                onValueChangeFinished = {
                    if (canSeek) {
                        onSeek((dragFraction * durationMs).toLong())
                    }
                    draggingSeek = false
                },
                enabled = canSeek,
                colors = SliderDefaults.colors(
                    thumbColor = AccentCyan,
                    activeTrackColor = AccentCyan,
                    inactiveTrackColor = ElevatedSurface
                )
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                val shownPos = if (draggingSeek && durationMs > 0L) {
                    (dragFraction * durationMs).toLong()
                } else playback.positionMs
                Text(
                    text = NetworkUtils.formatDurationMs(shownPos),
                    style = MaterialTheme.typography.bodySmall
                )
                Text(
                    text = if (playback.isLive) "Live Stream" else NetworkUtils.formatDurationMs(durationMs),
                    style = MaterialTheme.typography.bodySmall
                )
            }

            Spacer(Modifier.height(10.dp))

            // Transport buttons
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(
                    onClick = onStop,
                    enabled = connected,
                    modifier = Modifier.size(48.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Stop,
                        contentDescription = "Stop",
                        tint = if (connected) TextPrimary else TextSecondary.copy(alpha = 0.4f),
                        modifier = Modifier.size(28.dp)
                    )
                }

                Spacer(Modifier.width(18.dp))

                val isPlaying = playback.transportState == TransportState.PLAYING
                FilledIconButton(
                    onClick = { if (isPlaying) onPause() else onPlay() },
                    enabled = connected,
                    modifier = Modifier.size(58.dp),
                    colors = IconButtonDefaults.filledIconButtonColors(
                        containerColor = AccentCyan,
                        contentColor = Color(0xFF002026),
                        disabledContainerColor = ElevatedSurface,
                        disabledContentColor = TextSecondary
                    )
                ) {
                    Icon(
                        imageVector = if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                        contentDescription = if (isPlaying) "Pause" else "Play",
                        modifier = Modifier.size(32.dp)
                    )
                }

                Spacer(Modifier.width(18.dp))

                IconButton(
                    onClick = onToggleMute,
                    enabled = connected && playback.volume != null,
                    modifier = Modifier.size(48.dp)
                ) {
                    Icon(
                        imageVector = if (playback.muted) Icons.Rounded.VolumeOff else Icons.Rounded.VolumeUp,
                        contentDescription = "Mute",
                        tint = if (connected && playback.volume != null) {
                            if (playback.muted) StatusAmber else TextPrimary
                        } else TextSecondary.copy(alpha = 0.35f),
                        modifier = Modifier.size(24.dp)
                    )
                }
            }

            // Receiver volume slider (shown only when RenderingControl reports volume)
            val vol = playback.volume
            if (connected && vol != null) {
                Spacer(Modifier.height(6.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = "Vol",
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.width(28.dp)
                    )
                    Slider(
                        value = vol.toFloat(),
                        onValueChange = { onVolumeChange(it.toInt()) },
                        valueRange = 0f..100f,
                        modifier = Modifier.weight(1f),
                        colors = SliderDefaults.colors(
                            thumbColor = TextPrimary,
                            activeTrackColor = AccentCyan.copy(alpha = 0.8f),
                            inactiveTrackColor = ElevatedSurface
                        )
                    )
                    Text(
                        text = "$vol%",
                        style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                        modifier = Modifier.width(38.dp)
                    )
                }
            }
        }
    }
}
