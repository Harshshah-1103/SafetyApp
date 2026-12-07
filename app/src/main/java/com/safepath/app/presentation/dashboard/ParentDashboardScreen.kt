package com.safepath.app.presentation.dashboard

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.BatteryChargingFull
import androidx.compose.material.icons.rounded.CloudDone
import androidx.compose.material.icons.rounded.CloudQueue
import androidx.compose.material.icons.rounded.EditLocationAlt
import androidx.compose.material.icons.rounded.GpsFixed
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.LinkOff
import androidx.compose.material.icons.rounded.LocationOff
import androidx.compose.material.icons.rounded.MyLocation
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.SignalCellularAlt
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.safepath.app.domain.model.LocationPayload
import com.safepath.app.domain.model.LocationSource
import com.safepath.app.domain.model.TrackingState
import com.safepath.app.presentation.dashboard.components.LiveTrackingMap
import com.safepath.app.presentation.setup.ChildSetupActivity
import com.safepath.app.util.PermissionHelper
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ParentDashboardScreen(
    onBackToSetup: () -> Unit,
    viewModel: ParentDashboardViewModel = hiltViewModel()
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val health = state.deviceHealth
    var childCodeInput by remember { mutableStateOf("") }
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                viewModel.refreshLocalStatus()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(state.linkedChildDeviceId) {
        if (state.linkedChildDeviceId.isNotBlank() && childCodeInput.isBlank()) {
            childCodeInput = state.linkedChildDeviceId
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = onBackToSetup) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back")
                    }
                },
                title = {
                    Column {
                        Text("Parent Dashboard", fontWeight = FontWeight.SemiBold)
                        val subtitle = if (state.isViewingRemoteDevice) {
                            "Tracking Child: ${state.linkedChildDeviceId}"
                        } else {
                            "This Device: ${state.ownDeviceId}"
                        }
                        Text(
                            text = subtitle,
                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace)
                        )
                    }
                },
                actions = {
                    IconButton(onClick = viewModel::forceSyncNow) {
                        Icon(Icons.Rounded.Sync, contentDescription = "Sync Pending")
                    }
                }
            )
        }
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            item {
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(
                            text = "Link Child Phone",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedTextField(
                                value = childCodeInput,
                                onValueChange = { childCodeInput = it.uppercase() },
                                placeholder = { Text("SP-XXXX-XXXX") },
                                singleLine = true,
                                modifier = Modifier.weight(1f)
                            )
                            Button(
                                onClick = { viewModel.linkChildDevice(childCodeInput) },
                                enabled = childCodeInput.trim().length >= 12
                            ) {
                                Icon(Icons.Rounded.Link, null)
                                Spacer(Modifier.width(4.dp))
                                Text("Link")
                            }
                        }
                        if (state.isViewingRemoteDevice) {
                            OutlinedButton(
                                onClick = {
                                    childCodeInput = ""
                                    viewModel.clearLinkedDevice()
                                },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Icon(Icons.Rounded.LinkOff, null)
                                Spacer(Modifier.width(6.dp))
                                Text("Switch Back to Local Device")
                            }
                        }
                    }
                }
            }

            state.cloudSyncError?.let { errorMsg ->
                item {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.errorContainer
                        )
                    ) {
                        Text(
                            text = errorMsg,
                            modifier = Modifier.padding(14.dp),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer
                        )
                    }
                }
            }

            item {
                LiveTrackingMap(
                    latestLocation = state.latestLocation,
                    history = state.historyLast24h,
                    onSelectManualLocation = if (!state.isViewingRemoteDevice) {
                        { lat, lng -> viewModel.setManualLocation(lat, lng) }
                    } else null
                )
            }

            item {
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text("Device Health", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Rounded.BatteryChargingFull, null, tint = MaterialTheme.colorScheme.primary)
                                Spacer(Modifier.width(4.dp))
                                Text("${health.batteryLevel}%")
                            }
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    imageVector = if (health.isOsLocationEnabled) Icons.Rounded.GpsFixed else Icons.Rounded.LocationOff,
                                    contentDescription = null,
                                    tint = if (health.isOsLocationEnabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
                                )
                                Spacer(Modifier.width(4.dp))
                                Text(
                                    text = when {
                                        !health.isOsLocationEnabled -> "System Location Off"
                                        health.isGpsEnabled -> "GPS On"
                                        else -> "Network Fallback"
                                    }
                                )
                            }
                            Text(
                                text = when (val ts = health.trackingState) {
                                    TrackingState.Idle -> if (state.isViewingRemoteDevice) "Awaiting child" else "Paused"
                                    TrackingState.GpsActive -> "GPS Active"
                                    is TrackingState.NetworkFallback -> ts.reason
                                    is TrackingState.OfflineQueued -> "Offline (${health.pendingSyncCount} queued)"
                                },
                                style = MaterialTheme.typography.labelLarge,
                                color = if (health.isOsLocationEnabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
                            )
                        }

                        if (!health.isOsLocationEnabled) {
                            Text(
                                text = "Android Location Services are turned off, so Wi-Fi/Cell scanning is blocked by the OS and SafePath falls back to cached/IP estimates.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error
                            )
                        }

                        if (state.isViewingRemoteDevice && (!health.isOsLocationEnabled || !health.isGpsEnabled)) {
                            Button(
                                onClick = viewModel::requestChildLocationEnable,
                                modifier = Modifier.fillMaxWidth(),
                                colors = if (!health.isOsLocationEnabled) {
                                    ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                                } else {
                                    ButtonDefaults.buttonColors()
                                }
                            ) {
                                Icon(Icons.Rounded.NotificationsActive, contentDescription = null)
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    if (health.isLocationEnableRequested) {
                                        "Re-Send Turn On Location Prompt"
                                    } else {
                                        "Ask Child to Turn On Location"
                                    }
                                )
                            }
                            state.locationRequestFeedback?.let { feedback ->
                                Text(
                                    text = feedback,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        } else if (!state.isViewingRemoteDevice && !health.isOsLocationEnabled) {
                            FilledTonalButton(
                                onClick = {
                                    val hostActivity = context as? ChildSetupActivity
                                    if (hostActivity != null) {
                                        hostActivity.promptTurnOnLocation()
                                    } else {
                                        context.startActivity(PermissionHelper.buildLocationSettingsIntent())
                                    }
                                },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Icon(Icons.Rounded.NotificationsActive, contentDescription = null)
                                Spacer(Modifier.width(8.dp))
                                Text("Turn On Device Location (1-Tap)")
                            }
                        }
                    }
                }
            }

            item {
                Text(
                    text = "Last 24 Hours (${state.historyLast24h.size})",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )
            }

            items(state.historyLast24h, key = { it.id }) { item ->
                HistoryRow(item)
            }
        }
    }
}

@Composable
private fun HistoryRow(item: LocationPayload) {
    val timeFormatter = remember { SimpleDateFormat("HH:mm:ss", Locale.getDefault()) }
    val sourceIcon = when (item.source) {
        LocationSource.GPS -> Icons.Rounded.GpsFixed
        LocationSource.FUSED -> Icons.Rounded.MyLocation
        LocationSource.WIFI -> Icons.Rounded.Wifi
        LocationSource.CELL -> Icons.Rounded.SignalCellularAlt
        LocationSource.CACHED -> Icons.Rounded.History
        LocationSource.IP -> Icons.Rounded.Public
        LocationSource.MANUAL -> Icons.Rounded.EditLocationAlt
    }
    val accuracyText = if (item.accuracy >= 1000f) {
        String.format(Locale.US, "±%.1fkm", item.accuracy / 1000f)
    } else {
        "±${item.accuracy.toInt()}m"
    }
    val sourceLabel = when (item.source) {
        LocationSource.CACHED -> "CACHED (old)"
        LocationSource.IP -> "IP ESTIMATE"
        LocationSource.MANUAL -> "MANUAL"
        else -> item.source.name
    }
    Card(Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Icon(
                    imageVector = sourceIcon,
                    contentDescription = item.source.name,
                    tint = MaterialTheme.colorScheme.primary
                )
                Column {
                    Text(
                        text = String.format(Locale.US, "%.5f, %.5f", item.latitude, item.longitude),
                        style = MaterialTheme.typography.bodyMedium.copy(
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Medium
                        )
                    )
                    Text(
                        text = "${timeFormatter.format(Date(item.timestamp))} • $sourceLabel • $accuracyText • ${item.batteryLevel}%",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            Icon(
                imageVector = if (item.isSynced) Icons.Rounded.CloudDone else Icons.Rounded.CloudQueue,
                contentDescription = if (item.isSynced) "Synced" else "Queued",
                tint = if (item.isSynced) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.secondary
            )
        }
    }
}
