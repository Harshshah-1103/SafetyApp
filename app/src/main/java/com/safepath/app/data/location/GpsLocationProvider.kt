package com.safepath.app.data.location

import android.annotation.SuppressLint
import android.content.Context
import android.location.LocationManager
import android.os.Looper
import com.google.android.gms.location.FusedLocationProviderClient
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.Priority
import com.safepath.app.domain.location.LocationProvider
import com.safepath.app.domain.model.LocationPayload
import com.safepath.app.domain.model.LocationSource
import com.safepath.app.util.PermissionHelper
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Primary high-accuracy strategy polling at a 10-second cadence via [FusedLocationProviderClient].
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
        return lm.isProviderEnabled(LocationManager.GPS_PROVIDER)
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

        val request = LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, intervalMillis)
            .setMinUpdateIntervalMillis((intervalMillis / 2).coerceAtLeast(5_000L))
            .build()

        val callback = object : LocationCallback() {
            override fun onLocationResult(result: LocationResult) {
                val loc = result.lastLocation ?: return
                if (loc.latitude == 0.0 && loc.longitude == 0.0) return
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

        awaitClose { fusedLocationClient.removeLocationUpdates(callback) }
    }
}
