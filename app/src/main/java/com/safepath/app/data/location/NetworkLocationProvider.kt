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
import com.google.gson.JsonParser
import com.safepath.app.data.local.dao.LocationDao
import com.safepath.app.domain.location.LocationProvider
import com.safepath.app.domain.model.LocationPayload
import com.safepath.app.domain.model.LocationSource
import com.safepath.app.domain.model.RawNetworkSignal
import com.safepath.app.util.PermissionHelper
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume

/**
 * Fallback location strategy collecting Wi-Fi BSSIDs via [WifiManager] and Cell IDs via
 * [TelephonyManager] whenever GPS is disabled or obstructed indoors.
 *
 * When Android's master Location toggle is turned off (which blocks FusedLocation and
 * LocationManager), it preserves the most recent valid position and falls back to
 * HTTPS IP geolocation so coordinates never collapse to 0.0, 0.0.
 */
@Singleton
class NetworkLocationProvider @Inject constructor(
    @ApplicationContext private val context: Context,
    private val fusedLocationClient: FusedLocationProviderClient,
    private val batteryStatusProvider: BatteryStatusProvider,
    private val locationDao: LocationDao,
    private val okHttpClient: OkHttpClient
) : LocationProvider {

    override val providerSource: LocationSource = LocationSource.WIFI

    @Volatile
    private var cachedIpCoord: CachedCoord? = null

    override fun isAvailable(): Boolean = PermissionHelper.hasForegroundLocationPermission(context)

    override fun observeLocationUpdates(
        deviceId: String,
        intervalMillis: Long
    ): Flow<LocationPayload> = flow {
        while (currentCoroutineContext().isActive) {
            val wifi = collectWifiBssids()
            val cell = collectCellTowers()
            val source = if (wifi.isNotEmpty()) LocationSource.WIFI else LocationSource.CELL
            val resolved = resolveFallbackCoordinates()

            if (resolved != null) {
                emit(
                    LocationPayload(
                        deviceId = deviceId,
                        latitude = resolved.lat,
                        longitude = resolved.lng,
                        accuracy = resolved.accuracy,
                        timestamp = System.currentTimeMillis(),
                        source = source,
                        batteryLevel = batteryStatusProvider.getBatteryPercentage(),
                        rawNetworkData = wifi + cell
                    )
                )
            }
            delay(intervalMillis)
        }
    }

    private suspend fun resolveFallbackCoordinates(): ResolvedCoord? {
        // 1. Try balanced FusedLocation + OS LocationManager (gives ~20-200m indoors when Location is ON)
        val osLoc = fetchOsNetworkOrLastLocation()
        if (osLoc != null && isValidCoord(osLoc.lat, osLoc.lng) && osLoc.accuracy <= MAX_ACCURATE_METERS) {
            return osLoc
        }

        // 2. When OS master Location is OFF (or only coarse >250m readings are available),
        // preserve the last recorded accurate GPS/Wi-Fi fix (<= 250m) instead of jumping 25km to ISP IP.
        val accurateDb = locationDao.getLatestAccurate(MAX_ACCURATE_METERS)
        if (accurateDb != null && isValidCoord(accurateDb.latitude, accurateDb.longitude)) {
            return ResolvedCoord(
                lat = accurateDb.latitude,
                lng = accurateDb.longitude,
                accuracy = accurateDb.accuracy.coerceIn(100f, 200f)
            )
        }

        if (osLoc != null && isValidCoord(osLoc.lat, osLoc.lng)) {
            return osLoc
        }

        // 3. Only if NO accurate GPS/Wi-Fi fix has ever been saved on this device, fall back to IP geolocation
        val now = System.currentTimeMillis()
        val ipLoc = fetchIpGeolocationCached(now)
        if (ipLoc != null && isValidCoord(ipLoc.lat, ipLoc.lng)) {
            return ipLoc
        }

        // 4. Final offline safety net: reuse any valid coordinate from Room DB
        val cachedDb = locationDao.getLatestValid()
        if (cachedDb != null && isValidCoord(cachedDb.latitude, cachedDb.longitude)) {
            return ResolvedCoord(
                lat = cachedDb.latitude,
                lng = cachedDb.longitude,
                accuracy = cachedDb.accuracy.coerceAtLeast(250f)
            )
        }

        return null
    }

    @SuppressLint("MissingPermission")
    private suspend fun fetchOsNetworkOrLastLocation(): ResolvedCoord? {
        if (!PermissionHelper.hasForegroundLocationPermission(context)) return null

        val lm = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
        val anyProviderOn = lm != null && (
            runCatching { lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER) }.getOrDefault(false) ||
                runCatching { lm.isProviderEnabled(LocationManager.GPS_PROVIDER) }.getOrDefault(false)
            )

        if (anyProviderOn) {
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
        }

        val lastFused = withTimeoutOrNull(1_500L) {
            suspendCancellableCoroutine<Location?> { cont ->
                fusedLocationClient.lastLocation
                    .addOnSuccessListener { if (cont.isActive) cont.resume(it) }
                    .addOnFailureListener { if (cont.isActive) cont.resume(null) }
            }
        }
        if (lastFused != null && isValidCoord(lastFused.latitude, lastFused.longitude)) {
            return ResolvedCoord(lastFused.latitude, lastFused.longitude, lastFused.accuracy.coerceAtLeast(100f))
        }

        if (lm == null) return null
        val netLoc = runCatching { lm.getLastKnownLocation(LocationManager.NETWORK_PROVIDER) }.getOrNull()
        if (netLoc != null && isValidCoord(netLoc.latitude, netLoc.longitude)) {
            return ResolvedCoord(netLoc.latitude, netLoc.longitude, netLoc.accuracy.coerceAtLeast(100f))
        }

        val passiveLoc = runCatching { lm.getLastKnownLocation(LocationManager.PASSIVE_PROVIDER) }.getOrNull()
        if (passiveLoc != null && isValidCoord(passiveLoc.latitude, passiveLoc.longitude)) {
            return ResolvedCoord(passiveLoc.latitude, passiveLoc.longitude, passiveLoc.accuracy.coerceAtLeast(150f))
        }

        return null
    }

    private suspend fun fetchIpGeolocationCached(now: Long): ResolvedCoord? {
        val cached = cachedIpCoord
        if (cached != null && now - cached.fetchedAtMs < IP_GEO_CACHE_MS) {
            return cached.coord
        }

        val fresh = withContext(Dispatchers.IO) {
            queryIpWhoIs() ?: queryGeoJs()
        }
        if (fresh != null) {
            cachedIpCoord = CachedCoord(fresh, now)
        }
        return fresh
    }

    private fun queryIpWhoIs(): ResolvedCoord? = runCatching {
        val request = Request.Builder().url("https://ipwho.is/").get().build()
        okHttpClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) return@runCatching null
            val body = response.body?.string() ?: return@runCatching null
            val obj = JsonParser.parseString(body).asJsonObject
            if (obj.has("success") && !obj.get("success").asBoolean) return@runCatching null
            val lat = obj.get("latitude")?.asDouble ?: return@runCatching null
            val lng = obj.get("longitude")?.asDouble ?: return@runCatching null
            if (!isValidCoord(lat, lng)) return@runCatching null
            ResolvedCoord(lat = lat, lng = lng, accuracy = COARSE_IP_ACCURACY_METERS)
        }
    }.getOrNull()

    private fun queryGeoJs(): ResolvedCoord? = runCatching {
        val request = Request.Builder().url("https://get.geojs.io/v1/ip/geo.json").get().build()
        okHttpClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) return@runCatching null
            val body = response.body?.string() ?: return@runCatching null
            val obj = JsonParser.parseString(body).asJsonObject
            val lat = obj.get("latitude")?.asString?.toDoubleOrNull() ?: return@runCatching null
            val lng = obj.get("longitude")?.asString?.toDoubleOrNull() ?: return@runCatching null
            if (!isValidCoord(lat, lng)) return@runCatching null
            ResolvedCoord(lat = lat, lng = lng, accuracy = COARSE_IP_ACCURACY_METERS)
        }
    }.getOrNull()

    private fun isValidCoord(lat: Double, lng: Double): Boolean =
        lat in -90.0..90.0 && lng in -180.0..180.0 && (lat != 0.0 || lng != 0.0)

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

    private data class ResolvedCoord(val lat: Double, val lng: Double, val accuracy: Float)
    private data class CachedCoord(val coord: ResolvedCoord, val fetchedAtMs: Long)

    companion object {
        private const val MAX_ACCURATE_METERS = 250f
        private const val COARSE_IP_ACCURACY_METERS = 25_000f
        private const val IP_GEO_CACHE_MS = 60 * 1000L
    }
}
