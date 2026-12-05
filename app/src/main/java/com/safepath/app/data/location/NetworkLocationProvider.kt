package com.safepath.app.data.location

import android.annotation.SuppressLint
import android.content.Context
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
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume

/**
 * Fallback location strategy collecting Wi-Fi BSSIDs via [WifiManager] and Cell IDs via
 * [TelephonyManager] whenever GPS is disabled or obstructed indoors.
 */
@Singleton
class NetworkLocationProvider @Inject constructor(
    @ApplicationContext private val context: Context,
    private val fusedLocationClient: FusedLocationProviderClient,
    private val batteryStatusProvider: BatteryStatusProvider
) : LocationProvider {

    override val providerSource: LocationSource = LocationSource.WIFI

    override fun isAvailable(): Boolean = PermissionHelper.hasForegroundLocationPermission(context)

    override fun observeLocationUpdates(
        deviceId: String,
        intervalMillis: Long
    ): Flow<LocationPayload> = flow {
        while (currentCoroutineContext().isActive) {
            val wifi = collectWifiBssids()
            val cell = collectCellTowers()
            val source = if (wifi.isNotEmpty()) LocationSource.WIFI else LocationSource.CELL
            val (lat, lng, accuracy) = fetchBalancedOrLastLocation()

            emit(
                LocationPayload(
                    deviceId = deviceId,
                    latitude = lat,
                    longitude = lng,
                    accuracy = accuracy,
                    timestamp = System.currentTimeMillis(),
                    source = source,
                    batteryLevel = batteryStatusProvider.getBatteryPercentage(),
                    rawNetworkData = wifi + cell
                )
            )
            delay(intervalMillis)
        }
    }

    @SuppressLint("MissingPermission")
    @Suppress("DEPRECATION")
    private fun collectWifiBssids(): List<RawNetworkSignal> {
        if (!PermissionHelper.hasFineLocationPermission(context)) return emptyList()
        val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            ?: return emptyList()

        return runCatching {
            val scans = wm.scanResults.orEmpty()
                .sortedByDescending { it.level }
                .take(8)
                .mapNotNull { sr ->
                    val bssid = sr.BSSID?.takeIf { it.isNotBlank() && it != "02:00:00:00:00:00" }
                        ?: return@mapNotNull null
                    RawNetworkSignal(
                        type = RawNetworkSignal.SignalType.WIFI_BSSID,
                        identifier = bssid,
                        signalStrengthDbm = sr.level,
                        metadata = "freq=${sr.frequency}"
                    )
                }
            if (scans.isNotEmpty()) scans else {
                val active = wm.connectionInfo?.bssid
                    ?.takeIf { it.isNotBlank() && it != "02:00:00:00:00:00" }
                if (active != null) {
                    listOf(
                        RawNetworkSignal(
                            type = RawNetworkSignal.SignalType.WIFI_BSSID,
                            identifier = active,
                            signalStrengthDbm = wm.connectionInfo?.rssi ?: -70,
                            metadata = "active_ap"
                        )
                    )
                } else emptyList()
            }
        }.getOrDefault(emptyList())
    }

    @SuppressLint("MissingPermission")
    private fun collectCellTowers(): List<RawNetworkSignal> {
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

    @SuppressLint("MissingPermission")
    private suspend fun fetchBalancedOrLastLocation(): Triple<Double, Double, Float> {
        if (!PermissionHelper.hasForegroundLocationPermission(context)) {
            return Triple(0.0, 0.0, 999f)
        }
        val current = suspendCancellableCoroutine<android.location.Location?> { cont ->
            val cts = CancellationTokenSource()
            cont.invokeOnCancellation { cts.cancel() }
            fusedLocationClient.getCurrentLocation(Priority.PRIORITY_BALANCED_POWER_ACCURACY, cts.token)
                .addOnSuccessListener { if (cont.isActive) cont.resume(it) }
                .addOnFailureListener { if (cont.isActive) cont.resume(null) }
        }
        if (current != null) return Triple(current.latitude, current.longitude, current.accuracy)

        val last = suspendCancellableCoroutine<android.location.Location?> { cont ->
            fusedLocationClient.lastLocation
                .addOnSuccessListener { if (cont.isActive) cont.resume(it) }
                .addOnFailureListener { if (cont.isActive) cont.resume(null) }
        }
        return if (last != null) Triple(last.latitude, last.longitude, last.accuracy.coerceAtLeast(150f))
        else Triple(0.0, 0.0, 500f)
    }
}
