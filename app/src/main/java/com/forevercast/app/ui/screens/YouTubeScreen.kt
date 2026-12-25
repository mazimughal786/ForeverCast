package com.forevercast.app.ui.screens

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.material.icons.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SmartDisplay
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.mediarouter.app.MediaRouteButton
import com.forevercast.app.model.DialStatus
import com.forevercast.app.model.DlnaDevice
import com.forevercast.app.ui.components.BannerKind
import com.forevercast.app.ui.components.InfoBanner
import com.forevercast.app.ui.theme.AccentCyan
import com.forevercast.app.ui.theme.BorderSubtle
import com.forevercast.app.ui.theme.CardSurface
import com.forevercast.app.ui.theme.ElevatedSurface
import com.forevercast.app.ui.theme.TextPrimary
import com.forevercast.app.youtube.YouTubeVideoRef
import com.google.android.gms.cast.framework.CastButtonFactory

@Composable
fun YouTubeScreen(
    youtubeInput: String,
    youtubeRef: YouTubeVideoRef?,
    connectedDevice: DlnaDevice?,
    dialStatus: DialStatus?,
    isCheckingDial: Boolean,
    googleCastAvailable: Boolean,
    onInputChange: (String) -> Unit,
    onCheckDial: () -> Unit
) {
    val context = LocalContext.current

    fun openInYouTubeApp(url: String) {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
            setPackage("com.google.android.youtube")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        try {
            context.startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            runCatching {
                context.startActivity(
                    Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(text = "YouTube", style = MaterialTheme.typography.headlineSmall)
                Text(
                    text = "Official Google Cast & YouTube app launch",
                    style = MaterialTheme.typography.bodySmall
                )
            }
            // Official Google Cast button (real MediaRouteButton via Play Services Cast SDK)
            if (googleCastAvailable) {
                AndroidView(
                    factory = { ctx ->
                        MediaRouteButton(ctx).apply {
                            runCatching {
                                CastButtonFactory.setUpMediaRouteButton(ctx, this)
                            }
                        }
                    },
                    modifier = Modifier.size(44.dp)
                )
            }
        }

        // Open YouTube Video Card
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            colors = CardDefaults.cardColors(containerColor = CardSurface),
            border = BorderStroke(1.dp, BorderSubtle)
        ) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(text = "Open a YouTube Video", style = MaterialTheme.typography.titleMedium)
                OutlinedTextField(
                    value = youtubeInput,
                    onValueChange = onInputChange,
                    label = { Text("YouTube URL or 11-character video ID") },
                    leadingIcon = { Icon(Icons.Rounded.SmartDisplay, contentDescription = null, tint = Color(0xFFF87171)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp)
                )

                if (youtubeRef != null) {
                    InfoBanner(
                        message = "Parsed Video ID: ${youtubeRef.videoId}\n${youtubeRef.watchUrl}",
                        kind = BannerKind.SUCCESS
                    )
                } else if (youtubeInput.isNotBlank()) {
                    InfoBanner(
                        message = "Enter a valid YouTube link (youtube.com/watch?v=..., youtu.be/..., shorts/...) or 11-character ID.",
                        kind = BannerKind.WARNING
                    )
                }

                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(
                        onClick = {
                            val target = youtubeRef?.watchUrl ?: "https://www.youtube.com"
                            openInYouTubeApp(target)
                        },
                        modifier = Modifier.weight(1f).height(46.dp),
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = Color(0xFFDC2626),
                            contentColor = Color.White
                        )
                    ) {
                        Icon(Icons.Rounded.OpenInNew, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(if (youtubeRef != null) "Open Video" else "Open YouTube")
                    }
                }
            }
        }

        // Google Cast Compatibility Card
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            colors = CardDefaults.cardColors(containerColor = CardSurface),
            border = BorderStroke(1.dp, BorderSubtle)
        ) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.Cast, contentDescription = null, tint = AccentCyan, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(text = "Google Cast & DIAL Support", style = MaterialTheme.typography.titleMedium)
                }

                Text(
                    text = if (googleCastAvailable) {
                        "Official Google Cast SDK is active. Tap the Cast icon above to discover Google Cast devices (Chromecast / Android TV / Google TV) on your Wi-Fi."
                    } else {
                        "Google Cast Play Services is unavailable on this device."
                    },
                    style = MaterialTheme.typography.bodySmall
                )

                OutlinedButton(
                    onClick = onCheckDial,
                    enabled = !isCheckingDial,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, BorderSubtle)
                ) {
                    if (isCheckingDial) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = AccentCyan)
                    } else {
                        Icon(Icons.Rounded.Search, contentDescription = null, tint = TextPrimary, modifier = Modifier.size(18.dp))
                    }
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = if (connectedDevice != null) {
                            "Check ${connectedDevice.friendlyName} DIAL Support"
                        } else {
                            "Check Receiver DIAL Support"
                        },
                        color = TextPrimary
                    )
                }

                if (dialStatus != null) {
                    InfoBanner(
                        message = dialStatus.message,
                        kind = if (dialStatus.supported) BannerKind.SUCCESS else BannerKind.INFO
                    )
                }
            }
        }

        // Transparent Technical & DRM Notice
        InfoBanner(
            message = "Why YouTube cannot be streamed directly via DLNA: Forever Premium X uses UPnP/DLNA MPEG-TS, while YouTube uses protected adaptive streams and official Google Cast/DIAL protocols. ForeverCast does not bypass YouTube DRM, scrape restricted URLs, or simulate casting.",
            kind = BannerKind.INFO
        )
    }
}
