package com.forevercast.app.ui.screens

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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AddLink
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Tv
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.forevercast.app.model.ConnectionState
import com.forevercast.app.model.DlnaDevice
import com.forevercast.app.ui.components.BannerKind
import com.forevercast.app.ui.components.InfoBanner
import com.forevercast.app.ui.theme.AccentCyan
import com.forevercast.app.ui.theme.AccentCyanContainer
import com.forevercast.app.ui.theme.BorderSubtle
import com.forevercast.app.ui.theme.CardSurface
import com.forevercast.app.ui.theme.ElevatedSurface
import com.forevercast.app.ui.theme.StatusGreen
import com.forevercast.app.ui.theme.TextPrimary
import com.forevercast.app.ui.theme.TextSecondary

@Composable
fun ReceiversScreen(
    devices: List<DlnaDevice>,
    isScanning: Boolean,
    connectedDevice: DlnaDevice?,
    connectionState: ConnectionState,
    connectionMessage: String?,
    autoReconnect: Boolean,
    phoneWifiIp: String?,
    onScan: () -> Unit,
    onConnect: (DlnaDevice) -> Unit,
    onDisconnect: () -> Unit,
    onToggleAutoReconnect: (Boolean) -> Unit,
    onConnectManualIp: (String, (Boolean, String) -> Unit) -> Unit
) {
    var showManualDialog by remember { mutableStateOf(false) }
    var manualIp by remember { mutableStateOf("") }
    var manualFeedback by remember { mutableStateOf<Pair<Boolean, String>?>(null) }
    var probingManual by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column {
                Text(text = "Receivers", style = MaterialTheme.typography.headlineSmall)
                Text(
                    text = if (phoneWifiIp != null) "Phone IP: $phoneWifiIp" else "Not on Wi-Fi",
                    style = MaterialTheme.typography.bodySmall
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = {
                        manualFeedback = null
                        showManualDialog = true
                    },
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, BorderSubtle)
                ) {
                    Icon(Icons.Rounded.AddLink, contentDescription = null, modifier = Modifier.size(16.dp), tint = TextPrimary)
                    Spacer(Modifier.width(4.dp))
                    Text("IP", color = TextPrimary)
                }
                Button(
                    onClick = onScan,
                    enabled = !isScanning,
                    shape = RoundedCornerShape(10.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = AccentCyan,
                        contentColor = Color(0xFF002026)
                    )
                ) {
                    if (isScanning) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = Color(0xFF002026)
                        )
                    } else {
                        Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                    }
                    Spacer(Modifier.width(6.dp))
                    Text(if (isScanning) "Scanning" else "Scan")
                }
            }
        }

        // Auto-reconnect toggle card
        Card(
            shape = RoundedCornerShape(14.dp),
            colors = CardDefaults.cardColors(containerColor = CardSurface),
            border = BorderStroke(1.dp, BorderSubtle)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(text = "Auto-reconnect", style = MaterialTheme.typography.titleSmall)
                    Text(
                        text = "Reconnect to your last receiver when Wi-Fi returns",
                        style = MaterialTheme.typography.bodySmall
                    )
                }
                Switch(
                    checked = autoReconnect,
                    onCheckedChange = onToggleAutoReconnect,
                    colors = SwitchDefaults.colors(checkedTrackColor = AccentCyan)
                )
            }
        }

        if (!connectionMessage.isNullOrBlank()) {
            val kind = when (connectionState) {
                ConnectionState.CONNECTED -> BannerKind.SUCCESS
                ConnectionState.ERROR -> BannerKind.ERROR
                ConnectionState.RECONNECTING -> BannerKind.WARNING
                else -> BannerKind.INFO
            }
            InfoBanner(message = connectionMessage, kind = kind)
        }

        if (manualFeedback != null) {
            InfoBanner(
                message = manualFeedback!!.second,
                kind = if (manualFeedback!!.first) BannerKind.SUCCESS else BannerKind.ERROR
            )
        }

        if (devices.isEmpty()) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = CardSurface),
                border = BorderStroke(1.dp, BorderSubtle)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    if (isScanning) {
                        CircularProgressIndicator(color = AccentCyan, modifier = Modifier.size(32.dp))
                        Spacer(Modifier.height(12.dp))
                        Text("Searching Wi-Fi via SSDP…", style = MaterialTheme.typography.titleSmall)
                        Spacer(Modifier.height(4.dp))
                        Text(
                            "Looking for Forever Premium X and DLNA MediaRenderers",
                            style = MaterialTheme.typography.bodySmall
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Rounded.Tv,
                            contentDescription = null,
                            tint = TextSecondary,
                            modifier = Modifier.size(38.dp)
                        )
                        Spacer(Modifier.height(10.dp))
                        Text("No DLNA receivers found yet", style = MaterialTheme.typography.titleSmall)
                        Spacer(Modifier.height(4.dp))
                        Text(
                            "Ensure DLNA / DMR is enabled on your Forever Premium X and both devices share the same Wi-Fi network. You can also connect by IP.",
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                }
            }
        } else {
            LazyColumn(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                items(devices, key = { it.udn }) { device ->
                    val isThisConnected = connectedDevice?.udn == device.udn &&
                        connectionState == ConnectionState.CONNECTED
                    DeviceRowCard(
                        device = device,
                        isConnected = isThisConnected,
                        onConnect = { onConnect(device) },
                        onDisconnect = onDisconnect
                    )
                }
            }
        }
    }

    if (showManualDialog) {
        AlertDialog(
            onDismissRequest = { if (!probingManual) showManualDialog = false },
            containerColor = CardSurface,
            title = { Text("Connect by Receiver IP") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "Enter your Forever Premium X IP address (e.g. 192.168.1.50) or full UPnP description URL.",
                        style = MaterialTheme.typography.bodySmall
                    )
                    OutlinedTextField(
                        value = manualIp,
                        onValueChange = { manualIp = it },
                        label = { Text("IP address or description URL") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        probingManual = true
                        onConnectManualIp(manualIp) { ok, msg ->
                            probingManual = false
                            manualFeedback = ok to msg
                            if (ok) showManualDialog = false
                        }
                    },
                    enabled = manualIp.isNotBlank() && !probingManual,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = AccentCyan,
                        contentColor = Color(0xFF002026)
                    )
                ) {
                    Text(if (probingManual) "Probing…" else "Connect")
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { showManualDialog = false },
                    enabled = !probingManual
                ) {
                    Text("Cancel", color = TextSecondary)
                }
            }
        )
    }
}

@Composable
private fun DeviceRowCard(
    device: DlnaDevice,
    isConnected: Boolean,
    onConnect: () -> Unit,
    onDisconnect: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = CardSurface),
        border = BorderStroke(1.dp, if (isConnected) StatusGreen.copy(alpha = 0.55f) else BorderSubtle)
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Surface(
                    shape = RoundedCornerShape(11.dp),
                    color = if (isConnected) StatusGreen.copy(alpha = 0.14f) else ElevatedSurface,
                    modifier = Modifier.size(42.dp)
                ) {
                    Icon(
                        imageVector = if (isConnected) Icons.Rounded.CheckCircle else Icons.Rounded.Tv,
                        contentDescription = null,
                        tint = if (isConnected) StatusGreen else AccentCyan,
                        modifier = Modifier.padding(9.dp)
                    )
                }
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(text = device.friendlyName, style = MaterialTheme.typography.titleMedium)
                    Text(text = device.ipAddress, style = MaterialTheme.typography.bodySmall)
                }
                if (isConnected) {
                    OutlinedButton(
                        onClick = onDisconnect,
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(1.dp, BorderSubtle)
                    ) {
                        Text("Disconnect", color = TextPrimary)
                    }
                } else {
                    Button(
                        onClick = onConnect,
                        shape = RoundedCornerShape(10.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = AccentCyan,
                            contentColor = Color(0xFF002026)
                        )
                    ) {
                        Text("Connect")
                    }
                }
            }

            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (device.isForeverHint) {
                    TagChip(label = "Forever / STB Match", color = AccentCyan)
                }
                if (device.supportsMpegTsProtocol == true) {
                    TagChip(label = "video/mp2t OK", color = StatusGreen)
                }
                if (!device.dialApplicationUrl.isNullOrBlank()) {
                    TagChip(label = "DIAL", color = Color(0xFF38BDF8))
                }
                if (device.modelName.isNotBlank()) {
                    TagChip(label = device.modelName, color = TextSecondary)
                }
            }
        }
    }
}

@Composable
private fun TagChip(label: String, color: Color) {
    Surface(
        shape = RoundedCornerShape(6.dp),
        color = if (color == AccentCyan) AccentCyanContainer else color.copy(alpha = 0.14f)
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = color,
            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
        )
    }
}
