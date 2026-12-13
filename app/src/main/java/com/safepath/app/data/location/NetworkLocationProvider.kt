package com.safepath.app.data.location

import android.annotation.SuppressLint
import android.content.Context
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Bundle
import android.os.Looper
import android.os.SystemClock
import android.telephony.CellIdentityNr
import android.telephony.CellInfoGsm
import android.telephony.CellInfoLte
import android.telephony.CellInfoNr
import android.telephony.CellInfoWcdma
import android.telephony.TelephonyManager
import androidx.core.location.LocationManagerCompat
import com.google.android.gms.location.FusedLocationProviderClient
import com.google.android.gms.location.Priority
import com.google.android.gms.tasks.CancellationTokenSource
import com.safepath.app.BuildConfig
import com.safepath.app.data.local.dao.FingerprintDao
import com.safepath.app.data.local.dao.LocationDao
import com.safepath.app.data.local.entity.FingerprintEntity
import com.safepath.app.data.remote.api.BeaconDbApiService
import com.safepath.app.data.remote.api.GoogleGeolocationApiService
import com.safepath.app.data.remote.api.IpGeolocationApiService
import com.safepath.app.data.remote.dto.BeaconDbCellTower
import com.safepath.app.data.remote.dto.BeaconDbRequest
import com.safepath.app.data.remote.dto.BeaconDbWifiAp
import com.safepath.app.data.remote.dto.GoogleCellTower
import com.safepath.app.data.remote.dto.GoogleGeolocationRequest
import com.safepath.app.data.remote.dto.GoogleWifiAccessPoint
import com.safepath.app.domain.location.LocationProvider
import com.safepath.app.domain.model.LocationPayload
import com.safepath.app.domain.model.LocationSource
import com.safepath.app.domain.model.RawNetworkSignal
import com.safepath.app.util.PermissionHelper
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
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
import kotlin.math.pow

/**
 * Multi-tier non-GPS fallback provider implementing Priorities 2–6 cleanly without
 * bypassing Android permissions or faking accuracy/freshness:
 *
 * - **Priority 2 (`FUSED`):** Google Play Services Balanced Network + Android `NETWORK_PROVIDER`
 *   (target 50–100m when possible when OS Location is ON and GPS is OFF).
 * - **Priority 3 (`WIFI`):** Rate-limited fresh Wi-Fi scan BSSIDs -> zero-key BeaconDB Wi-Fi
 *   (`considerIp = false`) -> RSSI-weighted multi-AP local Room fingerprint trilateration.
 * - **Priority 4 (`CELL`):** Play Services Low-Power -> BeaconDB Cell Tower lookup (`considerIp = false`)
 *   -> local Cell fingerprint match.
 * - **Priority 5 (`CACHED`):** Recent Room / OS cached non-IP coordinate preserving original
 *   capture `timestamp` and `accuracy` (never labeled fresh).
 * - **Priority 6 (`IP`):** Server-side IP geolocation (`BeaconDB considerIp=true` -> `ipwho.is`)
 *   with honest coarse city/ISP accuracy when no better source is available.
 */
@Singleton
class NetworkLocationProvider @Inject constructor(
    @ApplicationContext private val context: Context,
    private val fusedLocationClient: FusedLocationProviderClient,
    private val batteryStatusProvider: BatteryStatusProvider,
    private val locationDao: LocationDao,
    private val fingerprintDao: FingerprintDao,
    private val beaconDbApiService: BeaconDbApiService,
    private val googleGeolocationApiService: GoogleGeolocationApiService,
    private val ipGeolocationApiService: IpGeolocationApiService,
    private val connectivityObserver: ConnectivityObserver
) : LocationProvider {

    override val providerSource: LocationSource = LocationSource.FUSED

    @Volatile
    private var lastWifiScanAtMs: Long = 0L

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
                        accuracy = accuracy,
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
                        accuracy = accuracy.coerceAtLeast(150f),
                        updatedAt = now
                    )
                )
            }
        }
        if (entities.isNotEmpty()) {
            runCatching {
                fingerprintDao.upsertAll(entities)
                fingerprintDao.trimToLast1000()
            }
        }
    }

    private suspend fun resolveNextFallbackFix(deviceId: String): LocationPayload? {
        val gpsOn = isGpsHardwareEnabled()
        val osLocationOn = isOsLocationEnabled()
        val enforced = !gpsOn || !osLocationOn
        val enforcementReason = when {
            !osLocationOn -> REASON_LOCATION_DISABLED_OVERRIDE
            !gpsOn -> REASON_GPS_DISABLED_OVERRIDE
            else -> null
        }
        val battery = batteryStatusProvider.getBatteryPercentage()
        val now = System.currentTimeMillis()

        // Always attempt aggressive rate-limited Wi-Fi & Cell scans with ACCESS_FINE_LOCATION
        triggerRateLimitedWifiScan(now)
        refreshCellInfoIfNeeded()

        val wifiSignals = collectTopWifiSignals()
        val cellSignals = collectCellTowerSignals()

        // Priority 2: Google Fused Network (Balanced + Aggressive Wi-Fi/RTT) + OS Network Provider (when OS Location is ON)
        var bestFusedCandidate: ResolvedCoord? = null
        if (osLocationOn) {
            bestFusedCandidate = coroutineScope {
                val highJob = async {
                    fetchFusedWithPriority(Priority.PRIORITY_HIGH_ACCURACY, 6_500L)
                }
                val balancedJob = async {
                    fetchFusedWithPriority(Priority.PRIORITY_BALANCED_POWER_ACCURACY, 6_500L)
                }
                val osNetJob = async { fetchOsNetworkProviderFix(5_000L) }
                val lastKnownJob = async {
                    fetchOsLastKnownLocation()?.takeIf {
                        (now - it.timestamp) in 0L..MAX_FRESH_OS_NETWORK_AGE_MS && it.accuracy <= 350f
                    }
                }
                listOfNotNull(
                    highJob.await(),
                    balancedJob.await(),
                    osNetJob.await(),
                    lastKnownJob.await()
                ).minByOrNull { it.accuracy }
            }

            if (bestFusedCandidate != null && bestFusedCandidate.accuracy <= TARGET_HIGH_ACCURACY_METERS) {
                recordFingerprintsForFix(
                    bestFusedCandidate.lat,
                    bestFusedCandidate.lng,
                    bestFusedCandidate.accuracy
                )
                return LocationPayload(
                    deviceId = deviceId,
                    latitude = bestFusedCandidate.lat,
                    longitude = bestFusedCandidate.lng,
                    accuracy = bestFusedCandidate.accuracy,
                    timestamp = bestFusedCandidate.timestamp,
                    source = if (enforced) LocationSource.ENFORCED_WIFI else LocationSource.FUSED,
                    batteryLevel = battery,
                    gpsEnabled = gpsOn,
                    isEnforced = enforced,
                    enforcementReason = enforcementReason,
                    rawNetworkData = wifiSignals
                )
            }
        }

        // Priority 3: Enforced Wi-Fi + Cell combined Geolocation API / BeaconDB / Local Fingerprints
        val wifiCandidate = resolveBestWifiPosition(wifiSignals, now)
        if (wifiCandidate != null && wifiCandidate.accuracy <= MAX_WIFI_ACCURACY_METERS) {
            if (bestFusedCandidate == null || wifiCandidate.accuracy <= bestFusedCandidate.accuracy) {
                recordFingerprintsForFix(wifiCandidate.lat, wifiCandidate.lng, wifiCandidate.accuracy)
                return LocationPayload(
                    deviceId = deviceId,
                    latitude = wifiCandidate.lat,
                    longitude = wifiCandidate.lng,
                    accuracy = wifiCandidate.accuracy,
                    timestamp = wifiCandidate.timestamp,
                    source = if (enforced) LocationSource.ENFORCED_WIFI else LocationSource.WIFI,
                    batteryLevel = battery,
                    gpsEnabled = gpsOn,
                    isEnforced = enforced,
                    enforcementReason = enforcementReason,
                    rawNetworkData = wifiSignals + cellSignals
                )
            }
        }

        // Return Fused candidate (<=500m) if Wi-Fi did not beat it
        if (bestFusedCandidate != null && bestFusedCandidate.accuracy <= MAX_FUSED_FALLBACK_METERS) {
            val resolvedSource = when {
                !enforced -> LocationSource.FUSED
                wifiSignals.isNotEmpty() -> LocationSource.ENFORCED_WIFI
                else -> LocationSource.ENFORCED_CELL
            }
            return LocationPayload(
                deviceId = deviceId,
                latitude = bestFusedCandidate.lat,
                longitude = bestFusedCandidate.lng,
                accuracy = bestFusedCandidate.accuracy,
                timestamp = bestFusedCandidate.timestamp,
                source = resolvedSource,
                batteryLevel = battery,
                gpsEnabled = gpsOn,
                isEnforced = enforced,
                enforcementReason = enforcementReason,
                rawNetworkData = wifiSignals + cellSignals
            )
        }

        // Priority 4: Cellular Positioning (Low-Power Fused / Geolocation API Cell / BeaconDB Cell / Cell Fingerprints)
        val lowPowerCell = if (osLocationOn) {
            fetchFusedWithPriority(Priority.PRIORITY_LOW_POWER, 3_500L)
                ?.takeIf { it.accuracy <= MAX_CELL_ACCURACY_METERS }
        } else null
        val beaconCell = resolveBeaconDbCellPosition(now)
        val localCell = resolveLocalCellFingerprint(cellSignals, now)
        val bestCell = listOfNotNull(lowPowerCell, beaconCell, localCell)
            .minByOrNull { it.accuracy }

        if (bestCell != null && bestCell.accuracy <= MAX_CELL_ACCURACY_METERS) {
            return LocationPayload(
                deviceId = deviceId,
                latitude = bestCell.lat,
                longitude = bestCell.lng,
                accuracy = bestCell.accuracy,
                timestamp = bestCell.timestamp,
                source = if (enforced) LocationSource.ENFORCED_CELL else LocationSource.CELL,
                batteryLevel = battery,
                gpsEnabled = gpsOn,
                isEnforced = enforced,
                enforcementReason = enforcementReason,
                rawNetworkData = wifiSignals + cellSignals
            )
        }

        // Priority 5: Recent Cached Location (honestly preserves original timestamp & accuracy)
        val recentCached = resolveRecentCachedFix(now)
        if (recentCached != null) {
            return LocationPayload(
                deviceId = deviceId,
                latitude = recentCached.lat,
                longitude = recentCached.lng,
                accuracy = recentCached.accuracy,
                timestamp = recentCached.timestamp,
                source = LocationSource.CACHED,
                batteryLevel = battery,
                gpsEnabled = gpsOn,
                isEnforced = enforced,
                enforcementReason = enforcementReason,
                rawNetworkData = wifiSignals + cellSignals
            )
        }

        // Priority 6: Server-Side IP Geolocation (last automated fallback when internet is available)
        val ipFix = resolveServerSideIpFix(now)
        if (ipFix != null) {
            return LocationPayload(
                deviceId = deviceId,
                latitude = ipFix.lat,
                longitude = ipFix.lng,
                accuracy = ipFix.accuracy,
                timestamp = ipFix.timestamp,
                source = LocationSource.IP,
                batteryLevel = battery,
                gpsEnabled = gpsOn,
                isEnforced = enforced,
                enforcementReason = enforcementReason,
                rawNetworkData = emptyList()
            )
        }

        return null
    }

    private suspend fun resolveBestWifiPosition(
        wifiSignals: List<RawNetworkSignal>,
        now: Long
    ): ResolvedCoord? {
        val wifiAps = collectBeaconDbWifiAps()
        val cellTowers = collectBeaconDbCellTowers()

        // A single visible access point is not enough to confidently identify a handset's
        // position. Require multiple APs or at least one usable cell tower.
        val googleFix = if (BuildConfig.GEOLOCATION_API_KEY.isNotBlank() &&
            (wifiAps.size >= 2 || cellTowers.isNotEmpty())
        ) {
            val googleReq = GoogleGeolocationRequest(
                radioType = cellTowers.firstOrNull()?.radioType,
                considerIp = false,
                wifiAccessPoints = wifiAps.takeIf { it.isNotEmpty() }?.map { ap ->
                    GoogleWifiAccessPoint(
                        macAddress = ap.macAddress,
                        signalStrength = ap.signalStrength,
                        age = ap.age,
                        channel = ap.channel
                    )
                },
                cellTowers = cellTowers.takeIf { it.isNotEmpty() }?.map { tower ->
                    GoogleCellTower(
                        cellId = tower.cellId,
                        locationAreaCode = tower.locationAreaCode,
                        mobileCountryCode = tower.mobileCountryCode,
                        mobileNetworkCode = tower.mobileNetworkCode,
                        age = tower.age,
                        signalStrength = tower.signalStrength
                    )
                }
            )
            queryGoogleGeolocation(googleReq, defaultAccuracy = 50f, now = now)
                ?.takeIf { it.accuracy <= MAX_WIFI_ACCURACY_METERS }
        } else null

        val beaconFix = if (googleFix == null &&
            (wifiAps.size >= 2 || (wifiAps.size == 1 && cellTowers.isNotEmpty()))
        ) {
            queryBeaconDb(
                BeaconDbRequest(
                    considerIp = false,
                    wifiAccessPoints = wifiAps,
                    cellTowers = cellTowers.takeIf { it.isNotEmpty() }
                ),
                now
            )?.takeIf { it.accuracy <= MAX_WIFI_ACCURACY_METERS }
        } else null

        val localWeighted = resolveWeightedWifiFingerprint(wifiSignals, now)
        return listOfNotNull(googleFix, beaconFix, localWeighted).minByOrNull { it.accuracy }
    }

    private suspend fun resolveWeightedWifiFingerprint(
        wifiSignals: List<RawNetworkSignal>,
        now: Long
    ): ResolvedCoord? {
        if (wifiSignals.isEmpty()) return null
        val rssiByKey = wifiSignals.associate { "WIFI:${it.identifier}" to it.signalStrengthDbm }
        val matches = runCatching {
            fingerprintDao.findAllMatches(rssiByKey.keys.toList())
        }.getOrDefault(emptyList()).filter { isValidCoord(it.latitude, it.longitude) }

        if (matches.isEmpty()) return null
        if (matches.size == 1) {
            val single = matches.first()
            return ResolvedCoord(
                lat = single.latitude,
                lng = single.longitude,
                accuracy = single.accuracy,
                timestamp = now
            )
        }

        var sumLat = 0.0
        var sumLng = 0.0
        var sumWeights = 0.0
        matches.forEach { entity ->
            val rssi = (rssiByKey[entity.signalKey] ?: -75).coerceIn(-95, -30)
            val signalWeight = 10.0.pow((rssi + 100.0) / 20.0)
            val weight = signalWeight / entity.accuracy.coerceAtLeast(15f).toDouble()
            sumLat += entity.latitude * weight
            sumLng += entity.longitude * weight
            sumWeights += weight
        }
        if (sumWeights <= 0.0) return null

        val centroidLat = sumLat / sumWeights
        val centroidLng = sumLng / sumWeights
        val distResult = FloatArray(1)
        var maxSpread = 0f
        var baseAccuracy = Float.MAX_VALUE
        for (entity in matches) {
            Location.distanceBetween(centroidLat, centroidLng, entity.latitude, entity.longitude, distResult)
            if (distResult[0] > maxSpread) maxSpread = distResult[0]
            if (entity.accuracy < baseAccuracy) baseAccuracy = entity.accuracy
        }
        if (baseAccuracy == Float.MAX_VALUE) baseAccuracy = 50f
        val honestAccuracy = kotlin.math.max(baseAccuracy, (maxSpread * 0.6f) + 25f)
            .coerceAtMost(MAX_WIFI_ACCURACY_METERS)

        return ResolvedCoord(
            lat = centroidLat,
            lng = centroidLng,
            accuracy = honestAccuracy,
            timestamp = now
        )
    }

    private suspend fun resolveBeaconDbCellPosition(now: Long): ResolvedCoord? {
        val towers = collectBeaconDbCellTowers()
        if (towers.isEmpty()) return null

        if (BuildConfig.GEOLOCATION_API_KEY.isNotBlank()) {
            val googleReq = GoogleGeolocationRequest(
                radioType = towers.firstOrNull()?.radioType,
                considerIp = false,
                cellTowers = towers.map { tower ->
                    GoogleCellTower(
                        cellId = tower.cellId,
                        locationAreaCode = tower.locationAreaCode,
                        mobileCountryCode = tower.mobileCountryCode,
                        mobileNetworkCode = tower.mobileNetworkCode,
                        age = tower.age,
                        signalStrength = tower.signalStrength
                    )
                }
            )
            queryGoogleGeolocation(googleReq, defaultAccuracy = 300f, now = now)
                ?.takeIf { it.accuracy <= MAX_CELL_ACCURACY_METERS }
                ?.let { return it }
        }

        return queryBeaconDb(BeaconDbRequest(considerIp = false, cellTowers = towers), now)
            ?.takeIf { it.accuracy <= MAX_CELL_ACCURACY_METERS }
    }

    private suspend fun resolveLocalCellFingerprint(
        cellSignals: List<RawNetworkSignal>,
        now: Long
    ): ResolvedCoord? {
        if (cellSignals.isEmpty()) return null
        val match = runCatching {
            fingerprintDao.findBestMatch(cellSignals.map { "CELL:${it.identifier}" })
        }.getOrNull() ?: return null
        if (!isValidCoord(match.latitude, match.longitude)) return null
        return ResolvedCoord(match.latitude, match.longitude, match.accuracy, now)
    }

    private suspend fun resolveRecentCachedFix(now: Long): ResolvedCoord? {
        val candidates = mutableListOf<ResolvedCoord>()

        val roomFix = locationDao.getLatestAccurate(MAX_CELL_ACCURACY_METERS)
            ?: locationDao.getLastKnownGps()
            ?: locationDao.getLatestValid()
        if (roomFix != null && isValidCoord(roomFix.latitude, roomFix.longitude)) {
            candidates.add(ResolvedCoord(roomFix.latitude, roomFix.longitude, roomFix.accuracy, roomFix.timestamp))
        }

        fetchOsLastKnownLocation()?.let { candidates.add(it) }

        return candidates
            .filter { cand ->
                cand.timestamp > 0L && (now - cand.timestamp) in 0L..MAX_RECENT_CACHE_AGE_MS
            }
            .maxByOrNull { it.timestamp }
    }

    private suspend fun resolveServerSideIpFix(now: Long): ResolvedCoord? {
        if (!connectivityObserver.isCurrentlyOnline()) return null

        // 1. Free zero-key HTTPS IP geolocation via ipwho.is
        val ipWhoRes = withTimeoutOrNull(4_000L) {
            runCatching { ipGeolocationApiService.geolocateIp() }.getOrNull()
        }
        if (ipWhoRes != null && ipWhoRes.isSuccessful) {
            val body = ipWhoRes.body()
            val lat = body?.latitude
            val lng = body?.longitude
            if (body != null && body.success && lat != null && lng != null && isValidCoord(lat, lng)) {
                return ResolvedCoord(lat, lng, DEFAULT_IP_ACCURACY_METERS, now)
            }
        }

        // 2. Free zero-key HTTPS fallback via GeoJS
        val geoJsRes = withTimeoutOrNull(4_000L) {
            runCatching { ipGeolocationApiService.geolocateGeoJs() }.getOrNull()
        }
        if (geoJsRes != null && geoJsRes.isSuccessful) {
            val body = geoJsRes.body()
            val lat = body?.latitude?.toDoubleOrNull()
            val lng = body?.longitude?.toDoubleOrNull()
            if (lat != null && lng != null && isValidCoord(lat, lng)) {
                val accMeters = ((body.accuracyKm ?: 15).coerceAtLeast(5) * 1000f)
                return ResolvedCoord(lat, lng, accMeters, now)
            }
        }

        // 3. Free zero-key HTTPS fallback via FreeIpApi
        val freeIpRes = withTimeoutOrNull(4_000L) {
            runCatching { ipGeolocationApiService.geolocateFreeIpApi() }.getOrNull()
        }
        if (freeIpRes != null && freeIpRes.isSuccessful) {
            val body = freeIpRes.body()
            val lat = body?.latitude
            val lng = body?.longitude
            if (lat != null && lng != null && isValidCoord(lat, lng)) {
                return ResolvedCoord(lat, lng, DEFAULT_IP_ACCURACY_METERS, now)
            }
        }

        // 4. BeaconDB server-side IP estimate as final fallback
        return queryBeaconDb(BeaconDbRequest(considerIp = true), now)
    }

    private suspend fun queryGoogleGeolocation(
        request: GoogleGeolocationRequest,
        defaultAccuracy: Float,
        now: Long
    ): ResolvedCoord? {
        val key = BuildConfig.GEOLOCATION_API_KEY
        if (key.isBlank()) return null
        val response = withTimeoutOrNull(5_000L) {
            runCatching { googleGeolocationApiService.geolocate(key, request) }.getOrNull()
        } ?: return null

        if (!response.isSuccessful) return null
        val body = response.body() ?: return null
        val loc = body.location ?: return null
        if (!isValidCoord(loc.lat, loc.lng)) return null
        // Never invent a small accuracy radius when the geolocation service omits it.
        val acc = body.accuracy?.toFloat() ?: return null
        if (!acc.isFinite() || acc <= 0f) return null
        return ResolvedCoord(loc.lat, loc.lng, acc, now)
    }

    private suspend fun queryBeaconDb(request: BeaconDbRequest, now: Long): ResolvedCoord? {
        val response = withTimeoutOrNull(5_000L) {
            runCatching { beaconDbApiService.geolocate(request) }.getOrNull()
        } ?: return null

        if (!response.isSuccessful) return null
        val body = response.body() ?: return null
        val loc = body.location ?: return null
        if (!isValidCoord(loc.lat, loc.lng)) return null
        // Missing accuracy metadata must not be presented as a measured 150m fix.
        val acc = body.accuracy?.toFloat() ?: return null
        if (!acc.isFinite() || acc <= 0f) return null
        return ResolvedCoord(loc.lat, loc.lng, acc, now)
    }

    @SuppressLint("MissingPermission")
    private suspend fun fetchFusedWithPriority(priority: Int, timeoutMs: Long): ResolvedCoord? {
        if (!PermissionHelper.hasForegroundLocationPermission(context)) return null
        if (!isOsLocationEnabled()) return null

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
            ResolvedCoord(
                lat = current.latitude,
                lng = current.longitude,
                accuracy = if (current.hasAccuracy()) current.accuracy else 150f,
                timestamp = current.time.takeIf { it > 0L } ?: System.currentTimeMillis()
            )
        } else null
    }

    @SuppressLint("MissingPermission")
    private suspend fun fetchOsNetworkProviderFix(timeoutMs: Long): ResolvedCoord? {
        if (!PermissionHelper.hasForegroundLocationPermission(context)) return null
        val lm = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return null
        if (!runCatching { lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER) }.getOrDefault(false)) {
            return null
        }

        val current = withTimeoutOrNull(timeoutMs) {
            suspendCancellableCoroutine<Location?> { cont ->
                val listener = object : LocationListener {
                    override fun onLocationChanged(location: Location) {
                        runCatching { lm.removeUpdates(this) }
                        if (cont.isActive) cont.resume(location)
                    }

                    @Deprecated("Deprecated in Java")
                    override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
                    override fun onProviderEnabled(provider: String) {}
                    override fun onProviderDisabled(provider: String) {
                        runCatching { lm.removeUpdates(this) }
                        if (cont.isActive) cont.resume(null)
                    }
                }
                cont.invokeOnCancellation {
                    runCatching { lm.removeUpdates(listener) }
                }
                val requested = runCatching {
                    lm.requestLocationUpdates(
                        LocationManager.NETWORK_PROVIDER,
                        0L,
                        0f,
                        listener,
                        Looper.getMainLooper()
                    )
                }.isSuccess
                if (!requested && cont.isActive) {
                    cont.resume(null)
                }
            }
        }
        return if (current != null && isValidCoord(current.latitude, current.longitude)) {
            ResolvedCoord(
                lat = current.latitude,
                lng = current.longitude,
                accuracy = if (current.hasAccuracy()) current.accuracy else 200f,
                timestamp = current.time.takeIf { it > 0L } ?: System.currentTimeMillis()
            )
        } else null
    }

    @SuppressLint("MissingPermission")
    private suspend fun fetchOsLastKnownLocation(): ResolvedCoord? {
        if (!PermissionHelper.hasForegroundLocationPermission(context)) return null

        val candidates = mutableListOf<Location>()
        val lastFused = withTimeoutOrNull(1_500L) {
            suspendCancellableCoroutine<Location?> { cont ->
                fusedLocationClient.lastLocation
                    .addOnSuccessListener { if (cont.isActive) cont.resume(it) }
                    .addOnFailureListener { if (cont.isActive) cont.resume(null) }
            }
        }
        if (lastFused != null) candidates.add(lastFused)

        val lm = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
        if (lm != null) {
            listOf(
                LocationManager.GPS_PROVIDER,
                LocationManager.NETWORK_PROVIDER,
                LocationManager.PASSIVE_PROVIDER
            ).forEach { provider ->
                runCatching { lm.getLastKnownLocation(provider) }.getOrNull()?.let { candidates.add(it) }
            }
        }

        val best = candidates
            .filter {
                isValidCoord(it.latitude, it.longitude) &&
                    it.time > 0L &&
                    (!it.hasAccuracy() || it.accuracy <= MAX_CELL_ACCURACY_METERS)
            }
            .maxByOrNull { it.time } ?: return null

        return ResolvedCoord(
            lat = best.latitude,
            lng = best.longitude,
            accuracy = if (best.hasAccuracy()) best.accuracy else 200f,
            timestamp = best.time
        )
    }

    @SuppressLint("MissingPermission")
    @Suppress("DEPRECATION")
    private fun triggerRateLimitedWifiScan(now: Long) {
        if (now - lastWifiScanAtMs < WIFI_SCAN_THROTTLE_MS) return
        if (!PermissionHelper.hasFineLocationPermission(context)) return
        val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager ?: return
        lastWifiScanAtMs = now
        runCatching { wm.startScan() }
    }

    @SuppressLint("MissingPermission")
    @Suppress("DEPRECATION")
    private fun collectTopWifiSignals(): List<RawNetworkSignal> {
        if (!PermissionHelper.hasFineLocationPermission(context)) return emptyList()
        val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            ?: return emptyList()

        return runCatching {
            val nowElapsedUs = SystemClock.elapsedRealtimeNanos() / 1_000L
            val scans = wm.scanResults.orEmpty()
                .filter { result ->
                    val ageMs = (nowElapsedUs - result.timestamp) / 1_000L
                    !result.BSSID.isNullOrBlank() &&
                        result.BSSID != REDACTED_MAC &&
                        ageMs in 0L..MAX_WIFI_SCAN_AGE_MS
                }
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
    private suspend fun refreshCellInfoIfNeeded() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
        if (!PermissionHelper.hasFineLocationPermission(context)) return
        val tm = context.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager ?: return
        withTimeoutOrNull(1_500L) {
            suspendCancellableCoroutine<Unit> { cont ->
                runCatching {
                    tm.requestCellInfoUpdate(
                        context.mainExecutor,
                        object : TelephonyManager.CellInfoCallback() {
                            override fun onCellInfo(cellInfo: MutableList<android.telephony.CellInfo>) {
                                if (cont.isActive) cont.resume(Unit)
                            }

                            override fun onError(errorCode: Int, detail: Throwable?) {
                                if (cont.isActive) cont.resume(Unit)
                            }
                        }
                    )
                }.onFailure {
                    if (cont.isActive) cont.resume(Unit)
                }
            }
        }
    }

    @SuppressLint("MissingPermission")
    @Suppress("DEPRECATION")
    private fun collectBeaconDbWifiAps(): List<BeaconDbWifiAp> {
        if (!PermissionHelper.hasFineLocationPermission(context)) return emptyList()
        val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            ?: return emptyList()
        val elapsedMs = SystemClock.elapsedRealtime()

        return runCatching {
            val scans = wm.scanResults.orEmpty()
                .filter { result ->
                    val ageMs = (elapsedMs * 1_000L - result.timestamp) / 1_000L
                    !result.BSSID.isNullOrBlank() &&
                        result.BSSID != REDACTED_MAC &&
                        ageMs in 0L..MAX_WIFI_SCAN_AGE_MS
                }
                .sortedByDescending { it.level }
                .take(10)
                .map { sr ->
                    val ageMs = ((elapsedMs * 1_000L - sr.timestamp) / 1_000L).toInt().coerceAtLeast(0)
                    BeaconDbWifiAp(
                        macAddress = sr.BSSID.lowercase(),
                        signalStrength = sr.level,
                        channel = frequencyToChannel(sr.frequency),
                        age = ageMs
                    )
                }
            if (scans.isNotEmpty()) scans else {
                val activeBssid = wm.connectionInfo?.bssid
                    ?.takeIf { it.isNotBlank() && it != REDACTED_MAC }
                    ?.lowercase()
                if (activeBssid != null) {
                    listOf(
                        BeaconDbWifiAp(
                            macAddress = activeBssid,
                            signalStrength = wm.connectionInfo?.rssi ?: -70,
                            age = 0
                        )
                    )
                } else emptyList()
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
                    else -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && info is CellInfoNr) {
                        val id = info.cellIdentity as? CellIdentityNr ?: return@mapNotNull null
                        val mcc = id.mccString?.toIntOrNull() ?: return@mapNotNull null
                        val mnc = id.mncString?.toIntOrNull() ?: return@mapNotNull null
                        val nci = id.nci
                        val tac = id.tac
                        if (mcc in 1..999 && mnc in 0..999 && nci > 0L && nci != Long.MAX_VALUE && tac >= 0 && tac != Int.MAX_VALUE) {
                            BeaconDbCellTower(
                                radioType = "nr",
                                mobileCountryCode = mcc,
                                mobileNetworkCode = mnc,
                                locationAreaCode = tac,
                                cellId = nci,
                                signalStrength = info.cellSignalStrength.dbm
                            )
                        } else null
                    } else null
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

    private fun isOsLocationEnabled(): Boolean {
        val lm = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return false
        return runCatching { LocationManagerCompat.isLocationEnabled(lm) }.getOrDefault(false)
    }

    private fun isValidCoord(lat: Double, lng: Double): Boolean =
        lat in -90.0..90.0 && lng in -180.0..180.0 && (lat != 0.0 || lng != 0.0)

    private data class ResolvedCoord(
        val lat: Double,
        val lng: Double,
        val accuracy: Float,
        val timestamp: Long
    )

    companion object {
        private const val REDACTED_MAC = "02:00:00:00:00:00"
        // Android throttles scans system-wide; avoid requesting them every 10s and
        // never geolocate from scan results older than two minutes.
        private const val WIFI_SCAN_THROTTLE_MS = 30_000L
        private const val MAX_WIFI_SCAN_AGE_MS = 120_000L
        private const val MAX_FRESH_OS_NETWORK_AGE_MS = 120_000L
        private const val TARGET_HIGH_ACCURACY_METERS = 100f
        private const val MAX_FINGERPRINT_LEARN_ACCURACY = 250f
        private const val MAX_WIFI_ACCURACY_METERS = 500f
        private const val MAX_FUSED_FALLBACK_METERS = 500f
        private const val MAX_CELL_ACCURACY_METERS = 2000f
        // A day-old coordinate can be many kilometres away after travel.
        private const val MAX_RECENT_CACHE_AGE_MS = 5 * 60 * 1000L
        private const val DEFAULT_IP_ACCURACY_METERS = 15_000f
        const val REASON_GPS_DISABLED_OVERRIDE = "GPS_DISABLED_OVERRIDE"
        const val REASON_LOCATION_DISABLED_OVERRIDE = "LOCATION_DISABLED_OVERRIDE"
    }
}
