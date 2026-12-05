package com.safepath.app.data.location

import android.annotation.SuppressLint
import android.content.Context
import android.location.Location
import android.location.LocationManager
import android.os.Looper
import com.google.android.gms.location.FusedLocationProviderClient
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.Priority
import com.google.android.gms.tasks.CancellationTokenSource
import com.safepath.app.domain.location.LocationProvider
import com.safepath.app.domain.model.LocationPayload
import com.safepath.app.domain.model.LocationSource
import com.safepath.app.util.PermissionHelper
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume

/**
 * Primary high-accuracy strategy polling at a 10-second cadence via [FusedLocationProviderClient].
 *
 * Emits an immediate (<1-3s) initial fix from OS `lastLocation` or a quick
 * `PRIORITY_BALANCED_POWER_ACCURACY` probe while cold GPS satellites acquire,
 * so the parent map never stalls waiting for the first satellite lock indoors.
 */
@Singleton
class GpsLocationProvider @Inject constructor(
    @ApplicationContext private val context: Context,
    private val fusedLocationClient: FusedLocationProviderClient,
    private val batteryStatusProvider: BatteryStatusProvider
) : LocationProvider {

    override val providerSource: LocationSource = LocationSource.GPS

    override fun isAvailable(): Boolean {
        if (!PermissionHelper.hasForegroundLocationPermission(context)) return false
        val lm = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return false
        return runCatching { lm.isProviderEnabled(LocationManager.GPS_PROVIDER) }.getOrDefault(false)
    }

    @SuppressLint("MissingPermission")
    override fun observeLocationUpdates(
        deviceId: String,
        intervalMillis: Long
    ): Flow<LocationPayload> = callbackFlow {
        if (!PermissionHelper.hasForegroundLocationPermission(context)) {
            close()
            return@callbackFlow
        }

        val receivedHighAccuracyFix = AtomicBoolean(false)

        val request = LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, intervalMillis)
            .setMinUpdateIntervalMillis((intervalMillis / 2).coerceAtLeast(5_000L))
            .build()

        val callback = object : LocationCallback() {
            override fun onLocationResult(result: LocationResult) {
                val loc = result.lastLocation ?: return
                if (!isValidCoord(loc.latitude, loc.longitude)) return
                receivedHighAccuracyFix.set(true)
                trySend(
                    LocationPayload(
                        deviceId = deviceId,
                        latitude = loc.latitude,
                        longitude = loc.longitude,
                        accuracy = loc.accuracy,
                        timestamp = loc.time.takeIf { it > 0L } ?: System.currentTimeMillis(),
                        source = LocationSource.GPS,
                        batteryLevel = batteryStatusProvider.getBatteryPercentage(),
                        gpsEnabled = true,
                        rawNetworkData = emptyList()
                    )
                )
            }
        }

        fusedLocationClient.requestLocationUpdates(request, callback, Looper.getMainLooper())
            .addOnFailureListener { close(it) }

        // Instant startup fix so cold GPS satellite acquisition does not delay the first coordinate
        launch {
            var emittedInitial = false
            val lastLoc = fetchLastLocationFast()
            if (lastLoc != null &&
                isValidCoord(lastLoc.latitude, lastLoc.longitude) &&
                lastLoc.accuracy <= 250f &&
                (System.currentTimeMillis() - lastLoc.time) <= MAX_INITIAL_LAST_LOCATION_AGE_MS &&
                !receivedHighAccuracyFix.get()
            ) {
                trySend(
                    LocationPayload(
                        deviceId = deviceId,
                        latitude = lastLoc.latitude,
                        longitude = lastLoc.longitude,
                        accuracy = lastLoc.accuracy.coerceAtLeast(15f),
                        timestamp = lastLoc.time.takeIf { it > 0L } ?: System.currentTimeMillis(),
                        source = if (lastLoc.accuracy <= 35f) LocationSource.GPS else LocationSource.WIFI,
                        batteryLevel = batteryStatusProvider.getBatteryPercentage(),
                        gpsEnabled = true,
                        rawNetworkData = emptyList()
                    )
                )
                emittedInitial = true
            }

            if (!emittedInitial && !receivedHighAccuracyFix.get()) {
                val quickLoc = fetchQuickBalancedFix()
                if (quickLoc != null &&
                    isValidCoord(quickLoc.latitude, quickLoc.longitude) &&
                    quickLoc.accuracy <= 300f &&
                    !receivedHighAccuracyFix.get()
                ) {
                    trySend(
                        LocationPayload(
                            deviceId = deviceId,
                            latitude = quickLoc.latitude,
                            longitude = quickLoc.longitude,
                            accuracy = quickLoc.accuracy.coerceAtLeast(25f),
                            timestamp = quickLoc.time.takeIf { it > 0L } ?: System.currentTimeMillis(),
                            source = if (quickLoc.accuracy <= 35f) LocationSource.GPS else LocationSource.WIFI,
                            batteryLevel = batteryStatusProvider.getBatteryPercentage(),
                            gpsEnabled = true,
                            rawNetworkData = emptyList()
                        )
                    )
                }
            }
        }

        awaitClose { fusedLocationClient.removeLocationUpdates(callback) }
    }

    @SuppressLint("MissingPermission")
    private suspend fun fetchLastLocationFast(): Location? = withTimeoutOrNull(1_500L) {
        suspendCancellableCoroutine<Location?> { cont ->
            fusedLocationClient.lastLocation
                .addOnSuccessListener { if (cont.isActive) cont.resume(it) }
                .addOnFailureListener { if (cont.isActive) cont.resume(null) }
        }
    }

    @SuppressLint("MissingPermission")
    private suspend fun fetchQuickBalancedFix(): Location? = withTimeoutOrNull(3_500L) {
        suspendCancellableCoroutine<Location?> { cont ->
            val cts = CancellationTokenSource()
            cont.invokeOnCancellation { cts.cancel() }
            fusedLocationClient.getCurrentLocation(Priority.PRIORITY_BALANCED_POWER_ACCURACY, cts.token)
                .addOnSuccessListener { if (cont.isActive) cont.resume(it) }
                .addOnFailureListener { if (cont.isActive) cont.resume(null) }
        }
    }

    private fun isValidCoord(lat: Double, lng: Double): Boolean =
        lat in -90.0..90.0 && lng in -180.0..180.0 && (lat != 0.0 || lng != 0.0)

    companion object {
        private const val MAX_INITIAL_LAST_LOCATION_AGE_MS = 120_000L
    }
}
