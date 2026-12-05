package com.safepath.app.presentation.dashboard.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.safepath.app.domain.model.LocationPayload
import java.util.Locale

@Composable
fun LiveTrackingMap(
    latestLocation: LocationPayload?,
    history: List<LocationPayload>,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(250.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(Color(0xFFE6F0EE))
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

            if (latestLocation == null) return@Canvas

            val filteredHistory = if (latestLocation.accuracy < 1000f) {
                history.filter { it.accuracy < 1000f }
            } else {
                history
            }
            val points = (filteredHistory.take(20).reversed() + latestLocation)
            val minLat = points.minOf { it.latitude }
            val maxLat = points.maxOf { it.latitude }
            val minLng = points.minOf { it.longitude }
            val maxLng = points.maxOf { it.longitude }
            val latSpan = (maxLat - minLat).coerceAtLeast(0.002)
            val lngSpan = (maxLng - minLng).coerceAtLeast(0.002)
            val pad = 40.dp.toPx()

            fun toCanvasOffset(p: LocationPayload): Offset {
                val nx = ((p.longitude - minLng) / lngSpan).toFloat()
                val ny = 1f - ((p.latitude - minLat) / latSpan).toFloat()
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

            val marker = toCanvasOffset(latestLocation)
            drawCircle(Color(0x330F766E), radius = 26.dp.toPx(), center = marker)
            drawCircle(Color.White, radius = 10.dp.toPx(), center = marker)
            drawCircle(Color(0xFF0F766E), radius = 7.dp.toPx(), center = marker)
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
                    val accLabel = if (latestLocation.accuracy >= 1000f) {
                        String.format(Locale.US, "±%.1fkm • IP approx", latestLocation.accuracy / 1000f)
                    } else {
                        String.format(Locale.US, "±%.0fm", latestLocation.accuracy)
                    }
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
                        text = if (latestLocation.accuracy >= 1000f) {
                            "Turn Location ON briefly to lock within 10–200m"
                        } else {
                            "Source: ${latestLocation.source.name} • Signals: ${latestLocation.rawNetworkData.size}"
                        },
                        style = MaterialTheme.typography.bodySmall
                    )
                } else {
                    Text("Waiting for first location fix...", style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}
