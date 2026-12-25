package com.forevercast.app.ui.screens

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.forevercast.app.model.CastSourceInspection
import com.forevercast.app.model.DlnaDevice
import com.forevercast.app.model.HlsVariant
import com.forevercast.app.model.StreamDeliveryMode
import com.forevercast.app.network.NetworkUtils
import com.forevercast.app.ui.components.BannerKind
import com.forevercast.app.ui.components.ExoPlayerPreview
import com.forevercast.app.ui.components.InfoBanner
import com.forevercast.app.ui.theme.AccentCyan
import com.forevercast.app.ui.theme.AccentCyanContainer
import com.forevercast.app.ui.theme.BorderSubtle
import com.forevercast.app.ui.theme.CardSurface
import com.forevercast.app.ui.theme.ElevatedSurface
import com.forevercast.app.ui.theme.StatusAmber
import com.forevercast.app.ui.theme.StatusGreen
import com.forevercast.app.ui.theme.TextPrimary
import com.forevercast.app.ui.theme.TextSecondary

@Composable
fun CastVideosScreen(
    connectedDevice: DlnaDevice?,
    urlInput: String,
    isInspecting: Boolean,
    isCastingBusy: Boolean,
    inspection: CastSourceInspection?,
    selectedMode: StreamDeliveryMode?,
    selectedVariant: HlsVariant?,
    feedback: Pair<Boolean, String>?,
    previewUrl: String?,
    onUrlChange: (String) -> Unit,
    onInspectUrl: (String) -> Unit,
    onPickLocalUri: (Uri) -> Unit,
    onSelectMode: (StreamDeliveryMode) -> Unit,
    onSelectVariant: (HlsVariant) -> Unit,
    onCast: () -> Unit,
    onTogglePreview: (String?) -> Unit
) {
    val filePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) onPickLocalUri(uri)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(text = "Cast Videos", style = MaterialTheme.typography.headlineSmall)
        Text(
            text = if (connectedDevice != null) {
                "Target: ${connectedDevice.friendlyName} (${connectedDevice.ipAddress})"
            } else {
                "No receiver connected yet — connect on the Receivers tab before casting"
            },
            style = MaterialTheme.typography.bodySmall,
            color = if (connectedDevice != null) StatusGreen else StatusAmber
        )

        // Local Video Picker Card
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            colors = CardDefaults.cardColors(containerColor = CardSurface),
            border = BorderStroke(1.dp, BorderSubtle)
        ) {
            Column(modifier = Modifier.padding(14.dp)) {
                Text(text = "Local Android Video", style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "Pick an MPEG-TS (.ts/.m2ts) file for direct streaming, or an H.264/AAC MP4 to remux live into video/mp2t.",
                    style = MaterialTheme.typography.bodySmall
                )
                Spacer(Modifier.height(10.dp))
                OutlinedButton(
                    onClick = { filePicker.launch(arrayOf("video/*", "*/*")) },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, AccentCyan.copy(alpha = 0.5f))
                ) {
                    Icon(Icons.Rounded.FolderOpen, contentDescription = null, tint = AccentCyan, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Choose Video File", color = AccentCyan)
                }
            }
        }

        // Online Video URL Card
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            colors = CardDefaults.cardColors(containerColor = CardSurface),
            border = BorderStroke(1.dp, BorderSubtle)
        ) {
            Column(modifier = Modifier.padding(14.dp)) {
                Text(text = "Online Video URL", style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "Supports direct MPEG-TS (.ts), unencrypted HLS MPEG-TS (.m3u8 remuxed to video/mp2t), and direct MP4 URLs.",
                    style = MaterialTheme.typography.bodySmall
                )
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(
                    value = urlInput,
                    onValueChange = onUrlChange,
                    label = { Text("http:// or https:// stream URL") },
                    leadingIcon = { Icon(Icons.Rounded.Link, contentDescription = null) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp)
                )
                Spacer(Modifier.height(10.dp))
                Button(
                    onClick = { onInspectUrl(urlInput) },
                    enabled = urlInput.isNotBlank() && !isInspecting,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = ElevatedSurface,
                        contentColor = TextPrimary
                    )
                ) {
                    if (isInspecting) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = AccentCyan)
                        Spacer(Modifier.width(8.dp))
                        Text("Inspecting Stream…")
                    } else {
                        Text("Inspect Format & Qualities")
                    }
                }
            }
        }

        if (feedback != null) {
            InfoBanner(
                message = feedback.second,
                kind = if (feedback.first) BannerKind.ERROR else BannerKind.SUCCESS
            )
        }

        // Inspection Details + Mode & Quality Selection
        if (inspection != null) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = CardSurface),
                border = BorderStroke(1.dp, AccentCyan.copy(alpha = 0.35f))
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = inspection.sourceLabel,
                                style = MaterialTheme.typography.titleMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            val details = buildList {
                                add(inspection.format.label)
                                if (inspection.fileSizeBytes > 0L) add(NetworkUtils.formatBytes(inspection.fileSizeBytes))
                                if (inspection.durationMs > 0L) add(NetworkUtils.formatDurationMs(inspection.durationMs))
                                if (inspection.isLive) add("LIVE")
                            }.joinToString(" • ")
                            Text(text = details, style = MaterialTheme.typography.bodySmall)
                        }
                        if (selectedMode != null) {
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = AccentCyanContainer
                            ) {
                                Text(
                                    text = selectedMode.mimeType,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = AccentCyan,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                )
                            }
                        }
                    }

                    if (inspection.blockingError != null) {
                        InfoBanner(message = inspection.blockingError, kind = BannerKind.ERROR)
                    } else if (inspection.compatibilityWarning != null) {
                        InfoBanner(message = inspection.compatibilityWarning, kind = BannerKind.WARNING)
                    }

                    // Delivery mode selector (shown when multiple real options exist)
                    if (inspection.availableModes.size > 1) {
                        Text(text = "Streaming Mode", style = MaterialTheme.typography.titleSmall)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            inspection.availableModes.forEach { mode ->
                                FilterChip(
                                    selected = selectedMode == mode,
                                    onClick = { onSelectMode(mode) },
                                    label = { Text(mode.label, maxLines = 1) },
                                    colors = FilterChipDefaults.filterChipColors(
                                        selectedContainerColor = AccentCyanContainer,
                                        selectedLabelColor = AccentCyan
                                    )
                                )
                            }
                        }
                    }

                    // HLS Quality Variant Selection (only when master playlist provides real qualities)
                    if (inspection.hlsVariants.isNotEmpty()) {
                        Text(text = "Select Stream Quality", style = MaterialTheme.typography.titleSmall)
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            inspection.hlsVariants.forEach { variant ->
                                val isSelected = selectedVariant?.url == variant.url
                                Surface(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { onSelectVariant(variant) },
                                    shape = RoundedCornerShape(10.dp),
                                    color = if (isSelected) AccentCyanContainer.copy(alpha = 0.6f) else ElevatedSurface
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        RadioButton(
                                            selected = isSelected,
                                            onClick = { onSelectVariant(variant) },
                                            colors = RadioButtonDefaults.colors(selectedColor = AccentCyan)
                                        )
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(text = variant.label, style = MaterialTheme.typography.titleSmall)
                                            val note = variant.compatibilityNote
                                                ?: if (variant.codecs.isNotBlank()) variant.codecs else "MPEG-TS candidate"
                                            Text(
                                                text = note,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = if (variant.isFullyCompatible) TextSecondary else StatusAmber
                                            )
                                        }
                                        if (variant.isFullyCompatible) {
                                            Icon(
                                                imageVector = Icons.Rounded.CheckCircle,
                                                contentDescription = null,
                                                tint = StatusGreen,
                                                modifier = Modifier.size(16.dp)
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    // Primary Cast & Local Preview actions
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Button(
                            onClick = onCast,
                            enabled = inspection.blockingError == null && selectedMode != null && !isCastingBusy,
                            modifier = Modifier.weight(1f).height(48.dp),
                            shape = RoundedCornerShape(12.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = AccentCyan,
                                contentColor = Color(0xFF002026)
                            )
                        ) {
                            if (isCastingBusy) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(18.dp),
                                    strokeWidth = 2.dp,
                                    color = Color(0xFF002026)
                                )
                            } else {
                                Icon(Icons.Rounded.Cast, contentDescription = null, modifier = Modifier.size(18.dp))
                            }
                            Spacer(Modifier.width(8.dp))
                            Text(if (isCastingBusy) "Starting…" else "Cast to Receiver")
                        }

                        val previewTarget = selectedVariant?.url ?: inspection.sourceUri
                        val showingPreview = previewUrl == previewTarget
                        OutlinedButton(
                            onClick = { onTogglePreview(previewTarget) },
                            modifier = Modifier.height(48.dp),
                            shape = RoundedCornerShape(12.dp),
                            border = BorderStroke(1.dp, BorderSubtle)
                        ) {
                            Icon(
                                imageVector = if (showingPreview) Icons.Rounded.VisibilityOff else Icons.Rounded.PlayArrow,
                                contentDescription = null,
                                tint = TextPrimary,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(Modifier.width(4.dp))
                            Text(if (showingPreview) "Hide" else "Preview", color = TextPrimary)
                        }
                    }

                    if (previewUrl != null) {
                        Spacer(Modifier.height(4.dp))
                        ExoPlayerPreview(mediaUrl = previewUrl)
                    }
                }
            }
        }
    }
}
