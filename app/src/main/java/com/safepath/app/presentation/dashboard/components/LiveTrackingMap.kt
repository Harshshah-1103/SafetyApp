package com.safepath.app.presentation.dashboard.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.safepath.app.domain.model.LocationPayload
import com.safepath.app.domain.model.LocationSource
import java.util.Locale

@Composable
fun LiveTrackingMap(
    latestLocation: LocationPayload?,
    history: List<LocationPayload>,
    modifier: Modifier = Modifier,
    onSelectManualLocation: ((Double, Double) -> Unit)? = null
) {
    var isPickMode by remember { mutableStateOf(false) }
    var showManualDialog by remember { mutableStateOf(false) }
    var latInput by remember { mutableStateOf("") }
    var lngInput by remember { mutableStateOf("") }
    var canvasSize by remember { mutableStateOf(IntSize.Zero) }
    val density = LocalDensity.current

    val filteredHistory = remember(latestLocation, history) {
        if (latestLocation != null && latestLocation.accuracy < 1000f) {
            history.filter { it.accuracy < 1000f }
        } else {
            history
        }
    }

    val points = remember(latestLocation, filteredHistory) {
        if (latestLocation == null) emptyList()
        else (filteredHistory.take(20).reversed() + latestLocation)
    }

    val bounds = remember(points, isPickMode) {
        if (points.isEmpty()) null else computeBounds(points, expandForPick = isPickMode)
    }

    val currentOnSelectManualLocation by rememberUpdatedState(onSelectManualLocation)

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(250.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(Color(0xFFE6F0EE))
            .onSizeChanged { canvasSize = it }
            .pointerInput(isPickMode, bounds) {
                val callback = currentOnSelectManualLocation
                if (isPickMode && callback != null) {
                    detectTapGestures { offset ->
                        val b = bounds
                        if (b == null) {
                            showManualDialog = true
                        } else {
                            val padPx = with(density) { 40.dp.toPx() }
                            val usableW = (canvasSize.width - padPx * 2).coerceAtLeast(1f)
                            val usableH = (canvasSize.height - padPx * 2).coerceAtLeast(1f)
                            val nx = ((offset.x - padPx) / usableW).coerceIn(0f, 1f)
                            val ny = ((offset.y - padPx) / usableH).coerceIn(0f, 1f)
                            val tappedLng = b.minLng + nx * b.lngSpan
                            val tappedLat = b.minLat + (1f - ny) * b.latSpan
                            callback(tappedLat, tappedLng)
                            isPickMode = false
                        }
                    }
                }
            }
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val step = 48.dp.toPx()
            var x = 0f
            while (x < size.width) {
                drawLine(Color(0xFFD2E3E0), Offset(x, 0f), Offset(x, size.height), 1.dp.toPx())
                x += step
            }
            var y = 0f
            while (y < size.height) {
                drawLine(Color(0xFFD2E3E0), Offset(0f, y), Offset(size.width, y), 1.dp.toPx())
                y += step
            }

            val loc = latestLocation ?: return@Canvas
            val b = bounds ?: return@Canvas
            val pad = 40.dp.toPx()

            fun toCanvasOffset(p: LocationPayload): Offset {
                val nx = ((p.longitude - b.minLng) / b.lngSpan).toFloat()
                val ny = 1f - ((p.latitude - b.minLat) / b.latSpan).toFloat()
                return Offset(
                    x = pad + nx * (size.width - pad * 2),
                    y = pad + ny * (size.height - pad * 2)
                )
            }

            if (points.size > 1) {
                val trail = Path().apply {
                    points.forEachIndexed { idx, p ->
                        val pt = toCanvasOffset(p)
                        if (idx == 0) moveTo(pt.x, pt.y) else lineTo(pt.x, pt.y)
                    }
                }
                drawPath(trail, color = Color(0xFF0F766E), style = Stroke(width = 3.dp.toPx()))
            }

            val marker = toCanvasOffset(loc)
            drawCircle(Color(0x330F766E), radius = 26.dp.toPx(), center = marker)
            drawCircle(Color.White, radius = 10.dp.toPx(), center = marker)
            drawCircle(Color(0xFF0F766E), radius = 7.dp.toPx(), center = marker)
        }

        if (onSelectManualLocation != null) {
            Row(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(10.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = if (isPickMode) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surface.copy(alpha = 0.92f),
                    tonalElevation = 2.dp
                ) {
                    TextButton(
                        onClick = {
                            if (latestLocation == null) {
                                latInput = ""
                                lngInput = ""
                                showManualDialog = true
                            } else {
                                isPickMode = !isPickMode
                            }
                        },
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp)
                    ) {
                        Text(
                            text = if (isPickMode) "Tap Map Now" else "Set Pin",
                            style = MaterialTheme.typography.labelMedium,
                            color = if (isPickMode) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.primary
                        )
                    }
                }
                if (isPickMode) {
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.92f),
                        tonalElevation = 2.dp
                    ) {
                        TextButton(
                            onClick = {
                                latInput = latestLocation?.latitude?.let { String.format(Locale.US, "%.5f", it) } ?: ""
                                lngInput = latestLocation?.longitude?.let { String.format(Locale.US, "%.5f", it) } ?: ""
                                showManualDialog = true
                            },
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp)
                        ) {
                            Text("Coords", style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }
            }
        }

        Surface(
            modifier = Modifier
                .align(Alignment.BottomStart)
                .padding(12.dp),
            shape = RoundedCornerShape(10.dp),
            color = MaterialTheme.colorScheme.surface.copy(alpha = 0.92f),
            tonalElevation = 2.dp
        ) {
            Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                if (latestLocation != null) {
                    val accLabel = formatAccuracyLabel(latestLocation)
                    Text(
                        text = String.format(
                            Locale.US,
                            "%.5f, %.5f (%s)",
                            latestLocation.latitude,
                            latestLocation.longitude,
                            accLabel
                        ),
                        style = MaterialTheme.typography.labelLarge.copy(
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.SemiBold
                        )
                    )
                    Text(
                        text = formatSourceSubtitle(latestLocation),
                        style = MaterialTheme.typography.bodySmall
                    )
                } else {
                    Text(
                        text = if (onSelectManualLocation != null) {
                            "Waiting for location fix • Tap Set Pin to choose manually"
                        } else {
                            "Waiting for first location fix..."
                        },
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }
        }
    }

    if (showManualDialog && onSelectManualLocation != null) {
        val parsedLat = latInput.trim().toDoubleOrNull()
        val parsedLng = lngInput.trim().toDoubleOrNull()
        val valid = parsedLat != null &&
            parsedLng != null &&
            parsedLat in -90.0..90.0 &&
            parsedLng in -180.0..180.0 &&
            (parsedLat != 0.0 || parsedLng != 0.0)

        AlertDialog(
            onDismissRequest = { showManualDialog = false },
            title = { Text("Set Current Location Manually") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "Used as manual fallback when Android Location services are turned off.",
                        style = MaterialTheme.typography.bodySmall
                    )
                    OutlinedTextField(
                        value = latInput,
                        onValueChange = { latInput = it },
                        label = { Text("Latitude") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal)
                    )
                    OutlinedTextField(
                        value = lngInput,
                        onValueChange = { lngInput = it },
                        label = { Text("Longitude") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal)
                    )
                }
            },
            confirmButton = {
                Button(
                    enabled = valid,
                    onClick = {
                        if (parsedLat != null && parsedLng != null) {
                            onSelectManualLocation(parsedLat, parsedLng)
                            showManualDialog = false
                            isPickMode = false
                        }
                    }
                ) {
                    Text("Save Pin")
                }
            },
            dismissButton = {
                TextButton(onClick = { showManualDialog = false }) {
                    Text("Cancel")
                }
            }
        )
    }
}

private data class MapBounds(
    val minLat: Double,
    val minLng: Double,
    val latSpan: Double,
    val lngSpan: Double
)

private fun computeBounds(points: List<LocationPayload>, expandForPick: Boolean): MapBounds {
    var rawMinLat = Double.POSITIVE_INFINITY
    var rawMaxLat = Double.NEGATIVE_INFINITY
    var rawMinLng = Double.POSITIVE_INFINITY
    var rawMaxLng = Double.NEGATIVE_INFINITY
    for (p in points) {
        if (p.latitude < rawMinLat) rawMinLat = p.latitude
        if (p.latitude > rawMaxLat) rawMaxLat = p.latitude
        if (p.longitude < rawMinLng) rawMinLng = p.longitude
        if (p.longitude > rawMaxLng) rawMaxLng = p.longitude
    }
    val minSpan = if (expandForPick) 0.008 else 0.002
    val latSpan = (rawMaxLat - rawMinLat).coerceAtLeast(minSpan)
    val lngSpan = (rawMaxLng - rawMinLng).coerceAtLeast(minSpan)
    val centerLat = (rawMinLat + rawMaxLat) / 2.0
    val centerLng = (rawMinLng + rawMaxLng) / 2.0
    return MapBounds(
        minLat = centerLat - latSpan / 2.0,
        minLng = centerLng - lngSpan / 2.0,
        latSpan = latSpan,
        lngSpan = lngSpan
    )
}

private fun formatAccuracyLabel(location: LocationPayload): String = when {
    location.accuracy >= 1000f -> String.format(Locale.US, "±%.1fkm", location.accuracy / 1000f)
    else -> String.format(Locale.US, "±%.0fm", location.accuracy)
}

private fun formatSourceSubtitle(location: LocationPayload): String {
    val ageLabel = formatRelativeAge(location.timestamp)
    return when (location.source) {
        LocationSource.CACHED -> "CACHED ($ageLabel) • Historical fix (not live)"
        LocationSource.IP -> "IP ESTIMATE (Server IP) • Approx city area"
        LocationSource.MANUAL -> "MANUAL (Map Pin) • $ageLabel"
        LocationSource.FUSED -> "FUSED NETWORK • $ageLabel • Signals: ${location.rawNetworkData.size}"
        LocationSource.WIFI -> "WIFI POSITION • $ageLabel • APs: ${location.rawNetworkData.size}"
        LocationSource.CELL -> "CELL TOWER • $ageLabel • Towers: ${location.rawNetworkData.size}"
        LocationSource.ENFORCED_WIFI -> "ENFORCED WIFI • $ageLabel • APs: ${location.rawNetworkData.size}"
        LocationSource.ENFORCED_CELL -> "ENFORCED CELL • $ageLabel • Towers: ${location.rawNetworkData.size}"
        LocationSource.GPS -> "GPS • $ageLabel"
    }
}

private fun formatRelativeAge(timestampMs: Long): String {
    val diffSec = ((System.currentTimeMillis() - timestampMs) / 1000L).coerceAtLeast(0L)
    return when {
        diffSec < 60L -> "${diffSec}s ago"
        diffSec < 3600L -> "${diffSec / 60L}m ago"
        else -> "${diffSec / 3600L}h ago"
    }
}
