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
import com.safepath.app.data.local.dao.FingerprintDao
import com.safepath.app.data.local.dao.LocationDao
import com.safepath.app.data.local.entity.FingerprintEntity
import com.safepath.app.data.remote.api.BeaconDbApiService
import com.safepath.app.data.remote.dto.BeaconDbCellTower
import com.safepath.app.data.remote.dto.BeaconDbRequest
import com.safepath.app.data.remote.dto.BeaconDbWifiAp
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
 * 100% lifetime-free multi-source non-GPS fallback provider (zero paid API keys):
 *
 * 1. **Play Services Balanced Wi-Fi/Network (`WIFI`, <=200m):** Built-in Wi-Fi + cell triangulation.
 * 2. **BeaconDB Wi-Fi Geolocation (`WIFI`, <=500m):** Free, open-source, zero-key Ichnaea/MLS API
 *    using the top 10 strongest Wi-Fi BSSIDs (`considerIp = false`).
 * 3. **On-Device Wi-Fi Fingerprint Cache (`WIFI`):** Offline Room match against previously
 *    observed Wi-Fi routers learned from earlier accurate GPS/Wi-Fi fixes.
 * 4. **Play Services Low-Power Cell (`CELL`, <=500m):** Built-in cell-tower positioning.
 * 5. **BeaconDB Cell Tower Geolocation (`CELL`, <=2000m):** Free zero-key GSM/WCDMA/LTE cell lookup.
 * 6. **On-Device Cell Fingerprint Cache (`CELL`):** Offline Room match against learned cell towers.
 * 7. **Room `CACHED`:** Last known GPS or accurate Room coordinate so the map never jumps ~25 km.
 */
@Singleton
class NetworkLocationProvider @Inject constructor(
    @ApplicationContext private val context: Context,
    private val fusedLocationClient: FusedLocationProviderClient,
    private val batteryStatusProvider: BatteryStatusProvider,
    private val locationDao: LocationDao,
    private val fingerprintDao: FingerprintDao,
    private val beaconDbApiService: BeaconDbApiService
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

    suspend fun recordFingerprintsForFix(lat: Double, lng: Double, accuracy: Float) {
        if (!isValidCoord(lat, lng) || accuracy > MAX_FINGERPRINT_LEARN_ACCURACY) return
        val wifiSignals = collectTopWifiSignals()
        val cellSignals = collectCellTowerSignals()
        if (wifiSignals.isEmpty() && cellSignals.isEmpty()) return

        val now = System.currentTimeMillis()
        val entities = buildList {
            wifiSignals.forEach { sig ->
                add(
                    FingerprintEntity(
                        signalKey = "WIFI:${sig.identifier}",
                        latitude = lat,
                        longitude = lng,
                        accuracy = accuracy.coerceAtLeast(50f),
                        updatedAt = now
                    )
                )
            }
            cellSignals.forEach { sig ->
                add(
                    FingerprintEntity(
                        signalKey = "CELL:${sig.identifier}",
                        latitude = lat,
                        longitude = lng,
                        accuracy = accuracy.coerceAtLeast(200f),
                        updatedAt = now
                    )
                )
            }
        }
        if (entities.isNotEmpty()) {
            runCatching {
                fingerprintDao.upsertAll(entities)
                fingerprintDao.trimToLast250()
            }
        }
    }

    private suspend fun resolveNextFallbackFix(deviceId: String): LocationPayload? {
        val gpsOn = isGpsHardwareEnabled()
        val battery = batteryStatusProvider.getBatteryPercentage()
        val now = System.currentTimeMillis()
        val wifiSignals = collectTopWifiSignals()
        val cellSignals = collectCellTowerSignals()

        // 1. Free Play Services Balanced Wi-Fi/Network Triangulation (<200m indoors)
        val wifiFix = fetchFusedWithPriority(Priority.PRIORITY_BALANCED_POWER_ACCURACY, 5_000L)
        if (wifiFix != null && wifiFix.accuracy <= MAX_WIFI_OS_ACCURACY) {
            recordFingerprintsForFix(wifiFix.lat, wifiFix.lng, wifiFix.accuracy)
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

        // 2. Free Zero-Key BeaconDB Wi-Fi Geolocation (<=500m)
        val beaconWifiAps = collectBeaconDbWifiAps()
        if (beaconWifiAps.size >= 2) {
            val beaconWifiFix = queryBeaconDb(BeaconDbRequest(considerIp = false, wifiAccessPoints = beaconWifiAps))
            if (beaconWifiFix != null && beaconWifiFix.accuracy <= MAX_BEACONDB_WIFI_ACCURACY) {
                val acc = beaconWifiFix.accuracy.coerceAtLeast(40f)
                recordFingerprintsForFix(beaconWifiFix.lat, beaconWifiFix.lng, acc)
                return LocationPayload(
                    deviceId = deviceId,
                    latitude = beaconWifiFix.lat,
                    longitude = beaconWifiFix.lng,
                    accuracy = acc,
                    timestamp = now,
                    source = LocationSource.WIFI,
                    batteryLevel = battery,
                    gpsEnabled = gpsOn,
                    rawNetworkData = wifiSignals
                )
            }
        }

        // 3. Offline Local Wi-Fi Fingerprint Match (learned from prior accurate fixes)
        if (wifiSignals.isNotEmpty()) {
            val wifiMatch = runCatching {
                fingerprintDao.findBestMatch(wifiSignals.map { "WIFI:${it.identifier}" })
            }.getOrNull()
            if (wifiMatch != null && isValidCoord(wifiMatch.latitude, wifiMatch.longitude)) {
                return LocationPayload(
                    deviceId = deviceId,
                    latitude = wifiMatch.latitude,
                    longitude = wifiMatch.longitude,
                    accuracy = wifiMatch.accuracy.coerceAtLeast(75f),
                    timestamp = now,
                    source = LocationSource.WIFI,
                    batteryLevel = battery,
                    gpsEnabled = gpsOn,
                    rawNetworkData = wifiSignals
                )
            }
        }

        // 4. Free Play Services Low-Power Cell Triangulation (<=500m)
        val cellFix = wifiFix?.takeIf { it.accuracy <= MAX_CELL_OS_ACCURACY }
            ?: fetchFusedWithPriority(Priority.PRIORITY_LOW_POWER, 3_500L)?.takeIf {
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

        // 5. Free Zero-Key BeaconDB Cell Tower Geolocation (<=2000m)
        val beaconCells = collectBeaconDbCellTowers()
        if (beaconCells.isNotEmpty()) {
            val beaconCellFix = queryBeaconDb(BeaconDbRequest(considerIp = false, cellTowers = beaconCells))
            if (beaconCellFix != null && beaconCellFix.accuracy <= MAX_BEACONDB_CELL_ACCURACY) {
                return LocationPayload(
                    deviceId = deviceId,
                    latitude = beaconCellFix.lat,
                    longitude = beaconCellFix.lng,
                    accuracy = beaconCellFix.accuracy.coerceAtLeast(150f),
                    timestamp = now,
                    source = LocationSource.CELL,
                    batteryLevel = battery,
                    gpsEnabled = gpsOn,
                    rawNetworkData = wifiSignals + cellSignals
                )
            }
        }

        // 6. Offline Local Cell Tower Fingerprint Match
        if (cellSignals.isNotEmpty()) {
            val cellMatch = runCatching {
                fingerprintDao.findBestMatch(cellSignals.map { "CELL:${it.identifier}" })
            }.getOrNull()
            if (cellMatch != null && isValidCoord(cellMatch.latitude, cellMatch.longitude)) {
                return LocationPayload(
                    deviceId = deviceId,
                    latitude = cellMatch.latitude,
                    longitude = cellMatch.longitude,
                    accuracy = cellMatch.accuracy.coerceAtLeast(250f),
                    timestamp = now,
                    source = LocationSource.CELL,
                    batteryLevel = battery,
                    gpsEnabled = gpsOn,
                    rawNetworkData = wifiSignals + cellSignals
                )
            }
        }

        // 7. Room / OS Cached Fallback (lastKnownGps or last accurate Room fix -> prevents 25km IP drift)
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

    private suspend fun queryBeaconDb(request: BeaconDbRequest): ResolvedCoord? {
        val response = withTimeoutOrNull(5_000L) {
            runCatching { beaconDbApiService.geolocate(request) }.getOrNull()
        } ?: return null

        if (!response.isSuccessful) return null
        val body = response.body() ?: return null
        val loc = body.location ?: return null
        if (!isValidCoord(loc.lat, loc.lng)) return null
        val acc = (body.accuracy ?: 150.0).toFloat()
        return ResolvedCoord(loc.lat, loc.lng, acc)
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
    private fun collectBeaconDbWifiAps(): List<BeaconDbWifiAp> {
        if (!PermissionHelper.hasFineLocationPermission(context)) return emptyList()
        val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            ?: return emptyList()

        return runCatching {
            wm.scanResults.orEmpty()
                .filter { !it.BSSID.isNullOrBlank() && it.BSSID != REDACTED_MAC }
                .sortedByDescending { it.level }
                .take(10)
                .map { sr ->
                    BeaconDbWifiAp(
                        macAddress = sr.BSSID.lowercase(),
                        signalStrength = sr.level,
                        channel = frequencyToChannel(sr.frequency)
                    )
                }
        }.getOrDefault(emptyList())
    }

    @SuppressLint("MissingPermission")
    @Suppress("DEPRECATION")
    private fun collectBeaconDbCellTowers(): List<BeaconDbCellTower> {
        if (!PermissionHelper.hasFineLocationPermission(context)) return emptyList()
        val tm = context.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager
            ?: return emptyList()

        return runCatching {
            tm.allCellInfo.orEmpty().take(5).mapNotNull { info ->
                when (info) {
                    is CellInfoLte -> {
                        val id = info.cellIdentity
                        val mcc = (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) id.mccString?.toIntOrNull() else id.mcc)
                            ?: return@mapNotNull null
                        val mnc = (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) id.mncString?.toIntOrNull() else id.mnc)
                            ?: return@mapNotNull null
                        val ci = id.ci
                        val tac = id.tac
                        if (mcc in 1..999 && mnc in 0..999 && ci > 0 && ci != Int.MAX_VALUE && tac >= 0 && tac != Int.MAX_VALUE) {
                            BeaconDbCellTower(
                                radioType = "lte",
                                mobileCountryCode = mcc,
                                mobileNetworkCode = mnc,
                                locationAreaCode = tac,
                                cellId = ci.toLong(),
                                signalStrength = info.cellSignalStrength.dbm
                            )
                        } else null
                    }
                    is CellInfoGsm -> {
                        val id = info.cellIdentity
                        val mcc = (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) id.mccString?.toIntOrNull() else id.mcc)
                            ?: return@mapNotNull null
                        val mnc = (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) id.mncString?.toIntOrNull() else id.mnc)
                            ?: return@mapNotNull null
                        val cid = id.cid
                        val lac = id.lac
                        if (mcc in 1..999 && mnc in 0..999 && cid > 0 && cid != Int.MAX_VALUE && lac >= 0 && lac != Int.MAX_VALUE) {
                            BeaconDbCellTower(
                                radioType = "gsm",
                                mobileCountryCode = mcc,
                                mobileNetworkCode = mnc,
                                locationAreaCode = lac,
                                cellId = cid.toLong(),
                                signalStrength = info.cellSignalStrength.dbm
                            )
                        } else null
                    }
                    is CellInfoWcdma -> {
                        val id = info.cellIdentity
                        val mcc = (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) id.mccString?.toIntOrNull() else id.mcc)
                            ?: return@mapNotNull null
                        val mnc = (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) id.mncString?.toIntOrNull() else id.mnc)
                            ?: return@mapNotNull null
                        val cid = id.cid
                        val lac = id.lac
                        if (mcc in 1..999 && mnc in 0..999 && cid > 0 && cid != Int.MAX_VALUE && lac >= 0 && lac != Int.MAX_VALUE) {
                            BeaconDbCellTower(
                                radioType = "wcdma",
                                mobileCountryCode = mcc,
                                mobileNetworkCode = mnc,
                                locationAreaCode = lac,
                                cellId = cid.toLong(),
                                signalStrength = info.cellSignalStrength.dbm
                            )
                        } else null
                    }
                    else -> null
                }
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

    private fun frequencyToChannel(freqMhz: Int): Int? = when {
        freqMhz in 2412..2472 -> (freqMhz - 2412) / 5 + 1
        freqMhz == 2484 -> 14
        freqMhz in 5170..5825 -> (freqMhz - 5000) / 5
        else -> null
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
        private const val MAX_FINGERPRINT_LEARN_ACCURACY = 150f
        private const val MAX_WIFI_OS_ACCURACY = 200f
        private const val MAX_BEACONDB_WIFI_ACCURACY = 500f
        private const val MAX_CELL_OS_ACCURACY = 500f
        private const val MAX_BEACONDB_CELL_ACCURACY = 2000f
    }
}
