package com.safepath.app.data.location

import android.annotation.SuppressLint
import android.content.Context
import android.location.Location
import android.location.LocationManager
import android.net.wifi.WifiManager
import android.os.Build
import android.telephony.CellIdentityNr
import android.telephony.CellInfoGsm
import android.telephony.CellInfoLte
import android.telephony.CellInfoNr
import android.telephony.CellInfoWcdma
import android.telephony.TelephonyManager
import com.google.android.gms.location.FusedLocationProviderClient
import com.google.android.gms.location.Priority
import com.google.android.gms.tasks.CancellationTokenSource
import com.safepath.app.data.local.dao.LocationDao
import com.safepath.app.domain.location.LocationProvider
import com.safepath.app.domain.model.LocationPayload
import com.safepath.app.domain.model.LocationSource
import com.safepath.app.domain.model.RawNetworkSignal
import com.safepath.app.util.PermissionHelper
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume

/**
 * 100% free-forever network & cached fallback provider executing Priorities 2, 3, and 4
 * without any paid cloud APIs or billing keys:
 *
 * - **Priority 2 (Wi-Fi / Balanced Play Services):** Uses Google Play Services' built-in
 *   free Wi-Fi + cell triangulation (`PRIORITY_BALANCED_POWER_ACCURACY`, <=200m) plus
 *   top 10 strongest [WifiManager.scanResults] BSSID signals.
 * - **Priority 3 (Cell / Low-Power Play Services):** Uses Play Services cell-tower
 *   positioning (`PRIORITY_LOW_POWER`, <=500m) plus [TelephonyManager.allCellInfo] signals.
 * - **Priority 4 (Cached Fallback):** Falls back to `lastKnownGps` / last accurate Room fix
 *   with `source = CACHED` so the parent map marker never jumps ~25 km away.
 */
@Singleton
class NetworkLocationProvider @Inject constructor(
    @ApplicationContext private val context: Context,
    private val fusedLocationClient: FusedLocationProviderClient,
    private val batteryStatusProvider: BatteryStatusProvider,
    private val locationDao: LocationDao
) : LocationProvider {

    override val providerSource: LocationSource = LocationSource.WIFI

    override fun isAvailable(): Boolean = PermissionHelper.hasForegroundLocationPermission(context)

    override fun observeLocationUpdates(
        deviceId: String,
        intervalMillis: Long
    ): Flow<LocationPayload> = flow {
        while (currentCoroutineContext().isActive) {
            val payload = resolveNextFallbackFix(deviceId)
            if (payload != null) {
                emit(payload)
            }
            delay(intervalMillis)
        }
    }

    private suspend fun resolveNextFallbackFix(deviceId: String): LocationPayload? {
        val gpsOn = isGpsHardwareEnabled()
        val battery = batteryStatusProvider.getBatteryPercentage()
        val now = System.currentTimeMillis()
        val wifiSignals = collectTopWifiSignals()
        val cellSignals = collectCellTowerSignals()

        // Priority 2: Free Play Services Balanced Wi-Fi/Network Triangulation (<200m indoors)
        val wifiFix = fetchFusedWithPriority(Priority.PRIORITY_BALANCED_POWER_ACCURACY, 6_000L)
        if (wifiFix != null && wifiFix.accuracy <= MAX_WIFI_OS_ACCURACY) {
            return LocationPayload(
                deviceId = deviceId,
                latitude = wifiFix.lat,
                longitude = wifiFix.lng,
                accuracy = wifiFix.accuracy.coerceAtLeast(25f),
                timestamp = now,
                source = LocationSource.WIFI,
                batteryLevel = battery,
                gpsEnabled = gpsOn,
                rawNetworkData = wifiSignals
            )
        }

        // Priority 3: Free Play Services Low-Power Cell Triangulation (<=500m)
        val cellFix = wifiFix?.takeIf { it.accuracy <= MAX_CELL_OS_ACCURACY }
            ?: fetchFusedWithPriority(Priority.PRIORITY_LOW_POWER, 4_000L)?.takeIf {
                it.accuracy <= MAX_CELL_OS_ACCURACY
            }
        if (cellFix != null) {
            return LocationPayload(
                deviceId = deviceId,
                latitude = cellFix.lat,
                longitude = cellFix.lng,
                accuracy = cellFix.accuracy.coerceAtLeast(100f),
                timestamp = now,
                source = LocationSource.CELL,
                batteryLevel = battery,
                gpsEnabled = gpsOn,
                rawNetworkData = wifiSignals + cellSignals
            )
        }

        // Priority 4: Cached Fallback (lastKnownGps or last accurate Room fix -> prevents 25km IP drift)
        val lastGps = locationDao.getLastKnownGps() ?: locationDao.getLatestAccurate(MAX_CELL_OS_ACCURACY)
        if (lastGps != null && isValidCoord(lastGps.latitude, lastGps.longitude)) {
            return LocationPayload(
                deviceId = deviceId,
                latitude = lastGps.latitude,
                longitude = lastGps.longitude,
                accuracy = lastGps.accuracy.coerceAtLeast(100f),
                timestamp = now,
                source = LocationSource.CACHED,
                batteryLevel = battery,
                gpsEnabled = gpsOn,
                rawNetworkData = wifiSignals + cellSignals
            )
        }

        val osCached = fetchOsLastKnownLocation()
        if (osCached != null && isValidCoord(osCached.lat, osCached.lng)) {
            return LocationPayload(
                deviceId = deviceId,
                latitude = osCached.lat,
                longitude = osCached.lng,
                accuracy = osCached.accuracy.coerceAtLeast(100f),
                timestamp = now,
                source = LocationSource.CACHED,
                batteryLevel = battery,
                gpsEnabled = gpsOn,
                rawNetworkData = wifiSignals + cellSignals
            )
        }

        return null
    }

    @SuppressLint("MissingPermission")
    private suspend fun fetchFusedWithPriority(priority: Int, timeoutMs: Long): ResolvedCoord? {
        if (!PermissionHelper.hasForegroundLocationPermission(context)) return null
        val lm = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return null
        val anyProviderOn = runCatching { lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER) }.getOrDefault(false) ||
            runCatching { lm.isProviderEnabled(LocationManager.GPS_PROVIDER) }.getOrDefault(false)
        if (!anyProviderOn) return null

        val current = withTimeoutOrNull(timeoutMs) {
            suspendCancellableCoroutine<Location?> { cont ->
                val cts = CancellationTokenSource()
                cont.invokeOnCancellation { cts.cancel() }
                fusedLocationClient.getCurrentLocation(priority, cts.token)
                    .addOnSuccessListener { if (cont.isActive) cont.resume(it) }
                    .addOnFailureListener { if (cont.isActive) cont.resume(null) }
            }
        }
        return if (current != null && isValidCoord(current.latitude, current.longitude)) {
            ResolvedCoord(current.latitude, current.longitude, current.accuracy)
        } else {
            null
        }
    }

    @SuppressLint("MissingPermission")
    private suspend fun fetchOsLastKnownLocation(): ResolvedCoord? {
        if (!PermissionHelper.hasForegroundLocationPermission(context)) return null

        val lastFused = withTimeoutOrNull(1_500L) {
            suspendCancellableCoroutine<Location?> { cont ->
                fusedLocationClient.lastLocation
                    .addOnSuccessListener { if (cont.isActive) cont.resume(it) }
                    .addOnFailureListener { if (cont.isActive) cont.resume(null) }
            }
        }
        if (lastFused != null && isValidCoord(lastFused.latitude, lastFused.longitude) && lastFused.accuracy <= MAX_CELL_OS_ACCURACY) {
            return ResolvedCoord(lastFused.latitude, lastFused.longitude, lastFused.accuracy.coerceAtLeast(50f))
        }

        val lm = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return null
        val gpsLast = runCatching { lm.getLastKnownLocation(LocationManager.GPS_PROVIDER) }.getOrNull()
        if (gpsLast != null && isValidCoord(gpsLast.latitude, gpsLast.longitude)) {
            return ResolvedCoord(gpsLast.latitude, gpsLast.longitude, gpsLast.accuracy.coerceAtLeast(50f))
        }
        val netLast = runCatching { lm.getLastKnownLocation(LocationManager.NETWORK_PROVIDER) }.getOrNull()
        if (netLast != null && isValidCoord(netLast.latitude, netLast.longitude) && netLast.accuracy <= MAX_CELL_OS_ACCURACY) {
            return ResolvedCoord(netLast.latitude, netLast.longitude, netLast.accuracy.coerceAtLeast(100f))
        }
        return null
    }

    @SuppressLint("MissingPermission")
    @Suppress("DEPRECATION")
    private fun collectTopWifiSignals(): List<RawNetworkSignal> {
        if (!PermissionHelper.hasFineLocationPermission(context)) return emptyList()
        val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            ?: return emptyList()

        return runCatching {
            val scans = wm.scanResults.orEmpty()
                .filter { !it.BSSID.isNullOrBlank() && it.BSSID != REDACTED_MAC }
                .sortedByDescending { it.level }
                .take(10)
                .map { sr ->
                    RawNetworkSignal(
                        type = RawNetworkSignal.SignalType.WIFI_BSSID,
                        identifier = sr.BSSID.lowercase(),
                        signalStrengthDbm = sr.level,
                        metadata = "freq=${sr.frequency}"
                    )
                }
            if (scans.isNotEmpty()) scans else {
                val activeBssid = wm.connectionInfo?.bssid
                    ?.takeIf { it.isNotBlank() && it != REDACTED_MAC }
                    ?.lowercase()
                if (activeBssid != null) {
                    listOf(
                        RawNetworkSignal(
                            type = RawNetworkSignal.SignalType.WIFI_BSSID,
                            identifier = activeBssid,
                            signalStrengthDbm = wm.connectionInfo?.rssi ?: -70,
                            metadata = "active_ap"
                        )
                    )
                } else emptyList()
            }
        }.getOrDefault(emptyList())
    }

    @SuppressLint("MissingPermission")
    @Suppress("DEPRECATION")
    private fun collectCellTowerSignals(): List<RawNetworkSignal> {
        if (!PermissionHelper.hasFineLocationPermission(context)) return emptyList()
        val tm = context.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager
            ?: return emptyList()

        return runCatching {
            tm.allCellInfo.orEmpty().take(5).mapNotNull { info ->
                when (info) {
                    is CellInfoLte -> RawNetworkSignal(
                        RawNetworkSignal.SignalType.CELL_ID,
                        "LTE:${info.cellIdentity.ci}",
                        info.cellSignalStrength.dbm,
                        "tac=${info.cellIdentity.tac}"
                    )
                    is CellInfoGsm -> RawNetworkSignal(
                        RawNetworkSignal.SignalType.CELL_ID,
                        "GSM:${info.cellIdentity.cid}",
                        info.cellSignalStrength.dbm,
                        "lac=${info.cellIdentity.lac}"
                    )
                    is CellInfoWcdma -> RawNetworkSignal(
                        RawNetworkSignal.SignalType.CELL_ID,
                        "WCDMA:${info.cellIdentity.cid}",
                        info.cellSignalStrength.dbm,
                        "lac=${info.cellIdentity.lac}"
                    )
                    else -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && info is CellInfoNr) {
                        val nr = info.cellIdentity as? CellIdentityNr
                        RawNetworkSignal(
                            RawNetworkSignal.SignalType.CELL_ID,
                            "NR:${nr?.nci ?: 0L}",
                            info.cellSignalStrength.dbm,
                            "tac=${nr?.tac ?: -1}"
                        )
                    } else null
                }
            }
        }.getOrDefault(emptyList())
    }

    private fun isGpsHardwareEnabled(): Boolean {
        val lm = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return false
        return runCatching { lm.isProviderEnabled(LocationManager.GPS_PROVIDER) }.getOrDefault(false)
    }

    private fun isValidCoord(lat: Double, lng: Double): Boolean =
        lat in -90.0..90.0 && lng in -180.0..180.0 && (lat != 0.0 || lng != 0.0)

    private data class ResolvedCoord(val lat: Double, val lng: Double, val accuracy: Float)

    companion object {
        private const val REDACTED_MAC = "02:00:00:00:00:00"
        private const val MAX_WIFI_OS_ACCURACY = 200f
        private const val MAX_CELL_OS_ACCURACY = 500f
    }
}
