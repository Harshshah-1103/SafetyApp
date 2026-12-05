package com.safepath.app.data.location

import android.annotation.SuppressLint
import android.content.Context
import android.location.Location
import android.location.LocationManager
import android.net.wifi.WifiManager
import android.os.Build
import android.os.SystemClock
import android.telephony.CellIdentityNr
import android.telephony.CellInfoGsm
import android.telephony.CellInfoLte
import android.telephony.CellInfoNr
import android.telephony.CellInfoWcdma
import android.telephony.TelephonyManager
import android.util.Log
import com.google.android.gms.location.FusedLocationProviderClient
import com.google.android.gms.location.Priority
import com.google.android.gms.tasks.CancellationTokenSource
import com.safepath.app.data.local.dao.LocationDao
import com.safepath.app.data.remote.api.GoogleGeolocationApiService
import com.safepath.app.data.remote.dto.GoogleCellTowerDto
import com.safepath.app.data.remote.dto.GoogleGeolocationRequest
import com.safepath.app.data.remote.dto.GoogleWifiAccessPointDto
import com.safepath.app.domain.location.LocationProvider
import com.safepath.app.domain.model.LocationPayload
import com.safepath.app.domain.model.LocationSource
import com.safepath.app.domain.model.RawNetworkSignal
import com.safepath.app.domain.repository.DevicePreferencesRepository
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
 * Multi-source network & cached fallback provider executing Priorities 2, 3, and 4
 * of the SafePath Geo-Fallback Engine whenever GPS is disabled or stalled (>60s):
 *
 * - **Priority 2 (Wi-Fi Geolocation):** Collects the top 10 strongest [WifiManager.scanResults]
 *   (BSSID + RSSI + channel) and queries the Google Geolocation API (`/geolocation/v1/geolocate`)
 *   with `considerIp = false`. Returns `source = WIFI` and `accuracy = 50f` on success.
 * - **Priority 3 (Cell Tower Geolocation):** Collects GSM/WCDMA/LTE/5G-NR cell IDs from
 *   [TelephonyManager.allCellInfo] and queries `/geolocation/v1/geolocate`. Returns `source = CELL`
 *   and `accuracy = 300f` on success.
 * - **Priority 4 (Cached Fallback):** If Wi-Fi & Cell triangulation fail (e.g., offline or OS
 *   master Location switch disabled), falls back to the last known Room GPS/accurate fix with
 *   `source = CACHED` so the parent map marker never jumps ~25 km away to a carrier IP server.
 */
@Singleton
class NetworkLocationProvider @Inject constructor(
    @ApplicationContext private val context: Context,
    private val fusedLocationClient: FusedLocationProviderClient,
    private val batteryStatusProvider: BatteryStatusProvider,
    private val locationDao: LocationDao,
    private val geolocationApiService: GoogleGeolocationApiService,
    private val preferencesRepository: DevicePreferencesRepository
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
        val apiKey = preferencesRepository.getEffectiveGeolocationApiKey()

        // Priority 2: Wi-Fi Geolocation (Top 10 strongest APs -> Google Geolocation API -> 50f)
        val wifiScan = collectTopWifiAccessPoints()
        if (wifiScan.dtos.isNotEmpty() && apiKey.isNotBlank()) {
            val wifiFix = queryGoogleWifiGeolocation(apiKey, wifiScan.dtos)
            if (wifiFix != null) {
                return LocationPayload(
                    deviceId = deviceId,
                    latitude = wifiFix.first,
                    longitude = wifiFix.second,
                    accuracy = WIFI_ACCURACY_METERS,
                    timestamp = now,
                    source = LocationSource.WIFI,
                    batteryLevel = battery,
                    gpsEnabled = gpsOn,
                    rawNetworkData = wifiScan.signals
                )
            }
        }

        // Priority 2b: OS Fused Wi-Fi/Network triangulation (when Location ON & <200m indoors)
        val osNetwork = fetchOsNetworkLocation()
        if (osNetwork != null && osNetwork.accuracy <= MAX_WIFI_OS_ACCURACY) {
            return LocationPayload(
                deviceId = deviceId,
                latitude = osNetwork.lat,
                longitude = osNetwork.lng,
                accuracy = osNetwork.accuracy,
                timestamp = now,
                source = LocationSource.WIFI,
                batteryLevel = battery,
                gpsEnabled = gpsOn,
                rawNetworkData = wifiScan.signals
            )
        }

        // Priority 3: Cell Tower Geolocation (GSM/LTE/WCDMA/NR -> Google Geolocation API -> 300f)
        val cellScan = collectCellTowers()
        if (cellScan.dtos.isNotEmpty() && apiKey.isNotBlank()) {
            val cellFix = queryGoogleCellGeolocation(apiKey, cellScan)
            if (cellFix != null) {
                return LocationPayload(
                    deviceId = deviceId,
                    latitude = cellFix.first,
                    longitude = cellFix.second,
                    accuracy = CELL_ACCURACY_METERS,
                    timestamp = now,
                    source = LocationSource.CELL,
                    batteryLevel = battery,
                    gpsEnabled = gpsOn,
                    rawNetworkData = wifiScan.signals + cellScan.signals
                )
            }
        }

        // Priority 3b: OS Network fallback if within 500m
        if (osNetwork != null && osNetwork.accuracy <= MAX_CELL_OS_ACCURACY) {
            return LocationPayload(
                deviceId = deviceId,
                latitude = osNetwork.lat,
                longitude = osNetwork.lng,
                accuracy = osNetwork.accuracy,
                timestamp = now,
                source = LocationSource.CELL,
                batteryLevel = battery,
                gpsEnabled = gpsOn,
                rawNetworkData = wifiScan.signals + cellScan.signals
            )
        }

        // Priority 4: Cached Fallback (lastKnownGps or last accurate Room fix -> prevents 25km IP jump)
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
                rawNetworkData = wifiScan.signals + cellScan.signals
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
                rawNetworkData = wifiScan.signals + cellScan.signals
            )
        }

        return null
    }

    private suspend fun queryGoogleWifiGeolocation(
        apiKey: String,
        aps: List<GoogleWifiAccessPointDto>
    ): Pair<Double, Double>? = runCatching {
        val request = GoogleGeolocationRequest(
            considerIp = false,
            wifiAccessPoints = aps
        )
        val response = geolocationApiService.geolocate(apiKey, request)
        if (!response.isSuccessful) {
            Log.w(TAG, "Google Wi-Fi Geolocation failed HTTP ${response.code()}")
            return@runCatching null
        }
        val loc = response.body()?.location ?: return@runCatching null
        if (!isValidCoord(loc.lat, loc.lng)) return@runCatching null
        loc.lat to loc.lng
    }.onFailure {
        Log.w(TAG, "Google Wi-Fi Geolocation error: ${it.message}")
    }.getOrNull()

    private suspend fun queryGoogleCellGeolocation(
        apiKey: String,
        cellScan: CellScanBundle
    ): Pair<Double, Double>? = runCatching {
        val request = GoogleGeolocationRequest(
            homeMobileCountryCode = cellScan.homeMcc,
            homeMobileNetworkCode = cellScan.homeMnc,
            radioType = cellScan.radioType,
            carrier = cellScan.carrier,
            considerIp = false,
            cellTowers = cellScan.dtos
        )
        val response = geolocationApiService.geolocate(apiKey, request)
        if (!response.isSuccessful) {
            Log.w(TAG, "Google Cell Geolocation failed HTTP ${response.code()}")
            return@runCatching null
        }
        val loc = response.body()?.location ?: return@runCatching null
        if (!isValidCoord(loc.lat, loc.lng)) return@runCatching null
        loc.lat to loc.lng
    }.onFailure {
        Log.w(TAG, "Google Cell Geolocation error: ${it.message}")
    }.getOrNull()

    @SuppressLint("MissingPermission")
    private suspend fun fetchOsNetworkLocation(): ResolvedCoord? {
        if (!PermissionHelper.hasForegroundLocationPermission(context)) return null
        val lm = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return null
        val networkOn = runCatching { lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER) }.getOrDefault(false)
        if (!networkOn) return null

        val current = withTimeoutOrNull(6_000L) {
            suspendCancellableCoroutine<Location?> { cont ->
                val cts = CancellationTokenSource()
                cont.invokeOnCancellation { cts.cancel() }
                fusedLocationClient.getCurrentLocation(Priority.PRIORITY_BALANCED_POWER_ACCURACY, cts.token)
                    .addOnSuccessListener { if (cont.isActive) cont.resume(it) }
                    .addOnFailureListener { if (cont.isActive) cont.resume(null) }
            }
        }
        if (current != null && isValidCoord(current.latitude, current.longitude)) {
            return ResolvedCoord(current.latitude, current.longitude, current.accuracy.coerceAtLeast(25f))
        }
        return null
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
    private fun collectTopWifiAccessPoints(): WifiScanBundle {
        if (!PermissionHelper.hasFineLocationPermission(context)) {
            return WifiScanBundle(emptyList(), emptyList())
        }
        val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            ?: return WifiScanBundle(emptyList(), emptyList())

        return runCatching {
            val nowMicros = SystemClock.elapsedRealtimeNanos() / 1_000L
            val topScans = wm.scanResults.orEmpty()
                .filter { !it.BSSID.isNullOrBlank() && it.BSSID != REDACTED_MAC }
                .sortedByDescending { it.level }
                .take(10)

            if (topScans.isNotEmpty()) {
                val dtos = topScans.map { sr ->
                    val ageMs = ((nowMicros - sr.timestamp) / 1_000L).coerceIn(0L, 600_000L).toInt()
                    GoogleWifiAccessPointDto(
                        macAddress = sr.BSSID.lowercase(),
                        signalStrength = sr.level,
                        age = ageMs,
                        channel = frequencyToChannel(sr.frequency)
                    )
                }
                val signals = topScans.map { sr ->
                    RawNetworkSignal(
                        type = RawNetworkSignal.SignalType.WIFI_BSSID,
                        identifier = sr.BSSID.lowercase(),
                        signalStrengthDbm = sr.level,
                        metadata = "ch=${frequencyToChannel(sr.frequency) ?: -1}"
                    )
                }
                return@runCatching WifiScanBundle(dtos, signals)
            }

            val activeBssid = wm.connectionInfo?.bssid
                ?.takeIf { it.isNotBlank() && it != REDACTED_MAC }
                ?.lowercase()
            if (activeBssid != null) {
                val rssi = wm.connectionInfo?.rssi ?: -70
                WifiScanBundle(
                    dtos = listOf(GoogleWifiAccessPointDto(macAddress = activeBssid, signalStrength = rssi, age = 0)),
                    signals = listOf(
                        RawNetworkSignal(
                            type = RawNetworkSignal.SignalType.WIFI_BSSID,
                            identifier = activeBssid,
                            signalStrengthDbm = rssi,
                            metadata = "active_ap"
                        )
                    )
                )
            } else {
                WifiScanBundle(emptyList(), emptyList())
            }
        }.getOrDefault(WifiScanBundle(emptyList(), emptyList()))
    }

    @SuppressLint("MissingPermission")
    @Suppress("DEPRECATION")
    private fun collectCellTowers(): CellScanBundle {
        if (!PermissionHelper.hasFineLocationPermission(context)) {
            return CellScanBundle(null, null, null, null, emptyList(), emptyList())
        }
        val tm = context.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager
            ?: return CellScanBundle(null, null, null, null, emptyList(), emptyList())

        return runCatching {
            val netOp = tm.networkOperator.orEmpty()
            val fallbackMcc = netOp.take(3).toIntOrNull()
            val fallbackMnc = netOp.drop(3).toIntOrNull()
            val carrier = tm.networkOperatorName?.takeIf { it.isNotBlank() }
            val nowMs = SystemClock.elapsedRealtime()

            var detectedRadio: String? = null
            var detectedMcc = fallbackMcc
            var detectedMnc = fallbackMnc

            val dtos = mutableListOf<GoogleCellTowerDto>()
            val signals = mutableListOf<RawNetworkSignal>()

            tm.allCellInfo.orEmpty().take(5).forEach { info ->
                val ageMs = (nowMs - info.timeStamp / 1_000_000L).coerceIn(0L, 600_000L).toInt()
                when (info) {
                    is CellInfoLte -> {
                        val id = info.cellIdentity
                        val ci = id.ci.takeIf { it != Int.MAX_VALUE && it > 0 }?.toLong() ?: return@forEach
                        val tac = id.tac.takeIf { it != Int.MAX_VALUE && it >= 0 }
                        val mcc = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) id.mccString?.toIntOrNull() else id.mcc.takeIf { it != Int.MAX_VALUE && it > 0 }
                        val mnc = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) id.mncString?.toIntOrNull() else id.mnc.takeIf { it != Int.MAX_VALUE && it >= 0 }
                        val dbm = info.cellSignalStrength.dbm.takeIf { it != Int.MAX_VALUE }
                        val ta = info.cellSignalStrength.timingAdvance.takeIf { it != Int.MAX_VALUE && it >= 0 }

                        if (detectedRadio == null) detectedRadio = "lte"
                        if (detectedMcc == null) detectedMcc = mcc
                        if (detectedMnc == null) detectedMnc = mnc

                        dtos += GoogleCellTowerDto(
                            cellId = ci,
                            locationAreaCode = tac,
                            mobileCountryCode = mcc ?: fallbackMcc,
                            mobileNetworkCode = mnc ?: fallbackMnc,
                            age = ageMs,
                            signalStrength = dbm,
                            timingAdvance = ta
                        )
                        signals += RawNetworkSignal(RawNetworkSignal.SignalType.CELL_ID, "LTE:$ci", dbm ?: -95, "tac=${tac ?: -1}")
                    }

                    is CellInfoGsm -> {
                        val id = info.cellIdentity
                        val cid = id.cid.takeIf { it != Int.MAX_VALUE && it > 0 }?.toLong() ?: return@forEach
                        val lac = id.lac.takeIf { it != Int.MAX_VALUE && it >= 0 }
                        val mcc = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) id.mccString?.toIntOrNull() else id.mcc.takeIf { it != Int.MAX_VALUE && it > 0 }
                        val mnc = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) id.mncString?.toIntOrNull() else id.mnc.takeIf { it != Int.MAX_VALUE && it >= 0 }
                        val dbm = info.cellSignalStrength.dbm.takeIf { it != Int.MAX_VALUE }

                        if (detectedRadio == null) detectedRadio = "gsm"
                        if (detectedMcc == null) detectedMcc = mcc
                        if (detectedMnc == null) detectedMnc = mnc

                        dtos += GoogleCellTowerDto(
                            cellId = cid,
                            locationAreaCode = lac,
                            mobileCountryCode = mcc ?: fallbackMcc,
                            mobileNetworkCode = mnc ?: fallbackMnc,
                            age = ageMs,
                            signalStrength = dbm
                        )
                        signals += RawNetworkSignal(RawNetworkSignal.SignalType.CELL_ID, "GSM:$cid", dbm ?: -95, "lac=${lac ?: -1}")
                    }

                    is CellInfoWcdma -> {
                        val id = info.cellIdentity
                        val cid = id.cid.takeIf { it != Int.MAX_VALUE && it > 0 }?.toLong() ?: return@forEach
                        val lac = id.lac.takeIf { it != Int.MAX_VALUE && it >= 0 }
                        val mcc = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) id.mccString?.toIntOrNull() else id.mcc.takeIf { it != Int.MAX_VALUE && it > 0 }
                        val mnc = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) id.mncString?.toIntOrNull() else id.mnc.takeIf { it != Int.MAX_VALUE && it >= 0 }
                        val dbm = info.cellSignalStrength.dbm.takeIf { it != Int.MAX_VALUE }

                        if (detectedRadio == null) detectedRadio = "wcdma"
                        if (detectedMcc == null) detectedMcc = mcc
                        if (detectedMnc == null) detectedMnc = mnc

                        dtos += GoogleCellTowerDto(
                            cellId = cid,
                            locationAreaCode = lac,
                            mobileCountryCode = mcc ?: fallbackMcc,
                            mobileNetworkCode = mnc ?: fallbackMnc,
                            age = ageMs,
                            signalStrength = dbm
                        )
                        signals += RawNetworkSignal(RawNetworkSignal.SignalType.CELL_ID, "WCDMA:$cid", dbm ?: -95, "lac=${lac ?: -1}")
                    }

                    else -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && info is CellInfoNr) {
                        val nr = info.cellIdentity as? CellIdentityNr ?: return@forEach
                        val nci = nr.nci.takeIf { it != Long.MAX_VALUE && it > 0L } ?: return@forEach
                        val tac = nr.tac.takeIf { it != Int.MAX_VALUE && it >= 0 }
                        val mcc = nr.mccString?.toIntOrNull()
                        val mnc = nr.mncString?.toIntOrNull()
                        val dbm = info.cellSignalStrength.dbm.takeIf { it != Int.MAX_VALUE }

                        if (detectedRadio == null) detectedRadio = "nr"
                        if (detectedMcc == null) detectedMcc = mcc
                        if (detectedMnc == null) detectedMnc = mnc

                        dtos += GoogleCellTowerDto(
                            newRadioCellId = nci,
                            locationAreaCode = tac,
                            mobileCountryCode = mcc ?: fallbackMcc,
                            mobileNetworkCode = mnc ?: fallbackMnc,
                            age = ageMs,
                            signalStrength = dbm
                        )
                        signals += RawNetworkSignal(RawNetworkSignal.SignalType.CELL_ID, "NR:$nci", dbm ?: -95, "tac=${tac ?: -1}")
                    }
                }
            }

            CellScanBundle(detectedMcc, detectedMnc, detectedRadio, carrier, dtos, signals)
        }.getOrDefault(CellScanBundle(null, null, null, null, emptyList(), emptyList()))
    }

    private fun frequencyToChannel(freqMhz: Int): Int? = when (freqMhz) {
        2484 -> 14
        in 2412..2472 -> (freqMhz - 2407) / 5
        in 5170..5825 -> (freqMhz - 5000) / 5
        else -> null
    }

    private fun isGpsHardwareEnabled(): Boolean {
        val lm = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return false
        return runCatching { lm.isProviderEnabled(LocationManager.GPS_PROVIDER) }.getOrDefault(false)
    }

    private fun isValidCoord(lat: Double, lng: Double): Boolean =
        lat in -90.0..90.0 && lng in -180.0..180.0 && (lat != 0.0 || lng != 0.0)

    private data class ResolvedCoord(val lat: Double, val lng: Double, val accuracy: Float)
    private data class WifiScanBundle(
        val dtos: List<GoogleWifiAccessPointDto>,
        val signals: List<RawNetworkSignal>
    )
    private data class CellScanBundle(
        val homeMcc: Int?,
        val homeMnc: Int?,
        val radioType: String?,
        val carrier: String?,
        val dtos: List<GoogleCellTowerDto>,
        val signals: List<RawNetworkSignal>
    )

    companion object {
        private const val TAG = "NetworkLocationProvider"
        private const val REDACTED_MAC = "02:00:00:00:00:00"
        private const val WIFI_ACCURACY_METERS = 50f
        private const val CELL_ACCURACY_METERS = 300f
        private const val MAX_WIFI_OS_ACCURACY = 200f
        private const val MAX_CELL_OS_ACCURACY = 500f
    }
}
