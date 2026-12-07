package com.safepath.app.data.location

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.location.LocationManager
import android.os.Build
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat
import com.safepath.app.domain.location.LocationProvider
import com.safepath.app.domain.model.LocationPayload
import com.safepath.app.domain.model.LocationSource
import com.safepath.app.domain.model.TrackingState
import com.safepath.app.domain.repository.LocationRepository
import com.safepath.app.domain.usecase.SyncPendingLocationsUseCase
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Strategy Pattern coordinator implementing SafePath's 7-Priority Geo-Fallback Engine.
 *
 * **Why this strict priority hierarchy exists:**
 * When a user toggles the system GPS switch off or moves deep indoors, standard GPS-only
 * trackers stall and return `(0.0, 0.0)` or jump 25km+ to a coarse ISP/IP city node.
 * SafePath resolves the tightest honest estimate across 7 tiers:
 * 1. **GPS:** Instant startup probe (<60s fresh) + 10s `PRIORITY_HIGH_ACCURACY` (0–50m).
 *    Fails over within 15s if satellites cannot lock.
 * 2. **Fused Network:** Play Services Balanced + OS Network Provider (50–100m target when OS Location is ON).
 * 3. **Wi-Fi Positioning:** Top 10 strongest `WifiManager.scanResults` BSSIDs/RSSIs posted to
 *    Google Geolocation API (`/geolocation/v1/geolocate`) or zero-key BeaconDB (`considerIp = false`)
 *    plus RSSI-weighted local Room fingerprint trilateration (50–100m target).
 * 4. **Cell Tower Triangulation:** LTE/GSM/WCDMA/5G-NR `TelephonyManager.allCellInfo` via
 *    Play Services Low-Power + Geolocation API / BeaconDB (`considerIp = false`, ~300m).
 * 5. **Cached Fallback:** Recent non-IP `lastKnownGps` / Room coordinate preserving original
 *    timestamp and accuracy so the map pin never jumps 25km+ away when all RF lookups fail.
 * 6. **IP Estimate:** Server-side HTTPS IP geolocation strictly as a last automated resort.
 * 7. **Manual Pin:** User-selected map coordinate ([recordManualLocation]) when Location is off.
 */
@Singleton
class GeoFallbackEngine @Inject constructor(
    @ApplicationContext private val context: Context,
    private val gpsProvider: GpsLocationProvider,
    private val networkProvider: NetworkLocationProvider,
    private val connectivityObserver: ConnectivityObserver,
    private val batteryStatusProvider: BatteryStatusProvider,
    private val locationRepository: LocationRepository,
    private val syncPendingLocationsUseCase: SyncPendingLocationsUseCase
) {
    private val _trackingState = MutableStateFlow<TrackingState>(TrackingState.Idle)
    val trackingState: StateFlow<TrackingState> = _trackingState.asStateFlow()

    private val _isEnforcementMode = MutableStateFlow(false)
    val isEnforcementMode: StateFlow<Boolean> = _isEnforcementMode.asStateFlow()

    @Volatile
    private var currentStrategy: LocationProvider = gpsProvider
    private var engineJob: Job? = null
    private var lastGpsFixTimestamp: Long = 0L
    private var lastFallbackSwitchTimestamp: Long = 0L
    private var lastCachedUploadTimestamp: Long = 0L
    private var lastCachedSignature: String? = null
    private val refreshSignal = MutableStateFlow(0)

    fun isLoopActive(): Boolean = engineJob?.isActive == true

    @OptIn(ExperimentalCoroutinesApi::class)
    fun start(scope: CoroutineScope, deviceId: String) {
        if (engineJob?.isActive == true) return

        engineJob = scope.launch {
            val useGpsStrategy = MutableStateFlow(gpsProvider.isAvailable())
            _isEnforcementMode.value = !useGpsStrategy.value
            if (useGpsStrategy.value) {
                lastGpsFixTimestamp = System.currentTimeMillis()
            } else {
                lastFallbackSwitchTimestamp = System.currentTimeMillis()
            }

            launch {
                observeLocationModeChanges().collect { (gpsEnabled, osLocationOn) ->
                    val now = System.currentTimeMillis()
                    if (gpsEnabled) {
                        lastGpsFixTimestamp = now
                    } else {
                        lastFallbackSwitchTimestamp = now
                    }
                    lastCachedSignature = null
                    useGpsStrategy.value = gpsEnabled
                    _isEnforcementMode.value = !gpsEnabled || !osLocationOn
                    refreshSignal.value += 1
                    updateState(online = connectivityObserver.isCurrentlyOnline(), pending = 0)
                    locationRepository.syncDeviceStatus(deviceId)
                }
            }

            launch {
                while (isActive) {
                    delay(EVAL_INTERVAL_MS)
                    val now = System.currentTimeMillis()
                    if (!gpsProvider.isAvailable()) {
                        if (useGpsStrategy.value || !_isEnforcementMode.value) {
                            lastFallbackSwitchTimestamp = now
                            lastCachedSignature = null
                            useGpsStrategy.value = false
                            _isEnforcementMode.value = true
                            updateState(online = connectivityObserver.isCurrentlyOnline(), pending = 0)
                            locationRepository.syncDeviceStatus(deviceId)
                        }
                    } else if (useGpsStrategy.value) {
                        val elapsed = now - lastGpsFixTimestamp
                        if (lastGpsFixTimestamp > 0L && elapsed > GPS_TIMEOUT_MS) {
                            Log.w(TAG, "GPS stalled ${elapsed}ms (>15s); switching to Enforced Network Mode")
                            lastFallbackSwitchTimestamp = now
                            lastCachedSignature = null
                            useGpsStrategy.value = false
                            _isEnforcementMode.value = true
                            updateState(online = connectivityObserver.isCurrentlyOnline(), pending = 0)
                        }
                    } else {
                        // Re-probe GPS hardware every 60s when GPS switch is ON; stay in Enforcement Mode when GPS is OFF
                        val fallbackElapsed = now - lastFallbackSwitchTimestamp
                        if (fallbackElapsed >= GPS_RETRY_COOLDOWN_MS) {
                            lastGpsFixTimestamp = now
                            useGpsStrategy.value = true
                            _isEnforcementMode.value = false
                        }
                    }
                }
            }

            launch {
                connectivityObserver.observeOnlineStatus().collect { online ->
                    if (online) {
                        syncPendingLocationsUseCase()
                        updateState(online = true, pending = 0)
                    } else {
                        _trackingState.value = TrackingState.OfflineQueued(pendingCount = 1)
                    }
                }
            }

            combine(useGpsStrategy, refreshSignal) { shouldUseGps, _ -> shouldUseGps }
                .flatMapLatest { shouldUseGps ->
                    val gpsAvailable = shouldUseGps && gpsProvider.isAvailable()
                    currentStrategy = if (gpsAvailable) gpsProvider else networkProvider
                    _isEnforcementMode.value = !gpsAvailable
                    // 30s battery-saving interval in Enforcement Mode; 10s interval when GPS is active
                    val interval = if (gpsAvailable) GPS_INTERVAL_MS else ENFORCED_INTERVAL_MS
                    updateState(online = connectivityObserver.isCurrentlyOnline(), pending = 0)
                    currentStrategy.observeLocationUpdates(deviceId, interval)
                }
                .collect { payload -> handleIncomingFix(payload) }
        }
    }

    fun requestImmediateRefresh() {
        lastFallbackSwitchTimestamp = 0L
        lastCachedSignature = null
        refreshSignal.value += 1
    }

    fun stop() {
        engineJob?.cancel()
        engineJob = null
        _isEnforcementMode.value = false
        _trackingState.value = TrackingState.Idle
    }

    /**
     * Priority 7 fallback: Persists and syncs a user-selected manual position from the map
     * when Location services are completely disabled or indoor GPS/network signals are unavailable.
     */
    suspend fun recordManualLocation(deviceId: String, latitude: Double, longitude: Double): Boolean {
        if (latitude !in -90.0..90.0 || longitude !in -180.0..180.0 || (latitude == 0.0 && longitude == 0.0)) {
            return false
        }
        val payload = LocationPayload(
            deviceId = deviceId,
            latitude = latitude,
            longitude = longitude,
            accuracy = MANUAL_SELECTION_ACCURACY_METERS,
            timestamp = System.currentTimeMillis(),
            source = LocationSource.MANUAL,
            batteryLevel = batteryStatusProvider.getBatteryPercentage(),
            gpsEnabled = gpsProvider.isAvailable(),
            isEnforced = false,
            enforcementReason = null,
            rawNetworkData = emptyList()
        )
        val id = locationRepository.recordLocation(payload)
        val saved = payload.copy(id = id)
        if (connectivityObserver.isCurrentlyOnline()) {
            val synced = locationRepository.syncLocationToBackend(saved)
            updateState(online = synced, pending = if (synced) 0 else 1)
        } else {
            _trackingState.value = TrackingState.OfflineQueued(pendingCount = 1)
        }
        return true
    }

    private suspend fun handleIncomingFix(rawPayload: LocationPayload) {
        if (rawPayload.latitude == 0.0 && rawPayload.longitude == 0.0) {
            Log.w(TAG, "Ignoring 0.0/0.0 placeholder fix; preserving last valid coordinate")
            return
        }
        val payload = if (currentStrategy === networkProvider && !rawPayload.isEnforced) {
            val upgradedSource = when (rawPayload.source) {
                LocationSource.WIFI, LocationSource.FUSED -> LocationSource.ENFORCED_WIFI
                LocationSource.CELL -> LocationSource.ENFORCED_CELL
                else -> rawPayload.source
            }
            rawPayload.copy(
                source = upgradedSource,
                isEnforced = true,
                enforcementReason = NetworkLocationProvider.REASON_GPS_DISABLED_OVERRIDE
            )
        } else {
            rawPayload
        }

        val now = System.currentTimeMillis()

        // Preserve original capture timestamp; insert into Room only once if not already present
        if (payload.source == LocationSource.CACHED) {
            locationRepository.recordLocation(payload)
            val sig = "${payload.latitude},${payload.longitude},${payload.timestamp}"
            val online = connectivityObserver.isCurrentlyOnline()
            if (sig == lastCachedSignature && now - lastCachedUploadTimestamp < CACHED_SYNC_THROTTLE_MS) {
                updateState(online = online, pending = 0)
                return
            }
            lastCachedSignature = sig
            lastCachedUploadTimestamp = now
            if (online) {
                val synced = locationRepository.syncLocationToBackend(payload)
                updateState(online = synced, pending = if (synced) 0 else 1)
            } else {
                _trackingState.value = TrackingState.OfflineQueued(pendingCount = 1)
            }
            return
        }

        if (currentStrategy === gpsProvider && payload.source == LocationSource.GPS) {
            lastGpsFixTimestamp = now
        }

        if (payload.accuracy <= 250f &&
            (payload.source == LocationSource.GPS ||
                payload.source == LocationSource.FUSED ||
                payload.source == LocationSource.WIFI ||
                payload.source == LocationSource.ENFORCED_WIFI ||
                payload.source == LocationSource.CELL ||
                payload.source == LocationSource.ENFORCED_CELL)
        ) {
            networkProvider.recordFingerprintsForFix(payload.latitude, payload.longitude, payload.accuracy)
        }

        val id = locationRepository.recordLocation(payload)
        val saved = payload.copy(id = id)

        if (connectivityObserver.isCurrentlyOnline()) {
            val synced = locationRepository.syncLocationToBackend(saved)
            updateState(online = synced, pending = if (synced) 0 else 1)
        } else {
            _trackingState.value = TrackingState.OfflineQueued(pendingCount = 1)
        }
    }

    private fun updateState(online: Boolean, pending: Int) {
        _trackingState.value = when {
            !online -> TrackingState.OfflineQueued(pending)
            currentStrategy === gpsProvider -> TrackingState.GpsActive
            else -> {
                val lm = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
                val osLocationOn = lm != null && runCatching { LocationManagerCompat.isLocationEnabled(lm) }.getOrDefault(false)
                val reason = when {
                    !osLocationOn -> NetworkLocationProvider.REASON_LOCATION_DISABLED_OVERRIDE
                    else -> NetworkLocationProvider.REASON_GPS_DISABLED_OVERRIDE
                }
                TrackingState.EnforcedNetworkMode(reason)
            }
        }
    }

    private fun observeLocationModeChanges(): Flow<Pair<Boolean, Boolean>> = callbackFlow {
        val lm = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
        fun snapshot(): Pair<Boolean, Boolean> {
            val gpsOn = gpsProvider.isAvailable()
            val osOn = lm != null && runCatching { LocationManagerCompat.isLocationEnabled(lm) }.getOrDefault(false)
            return Pair(gpsOn, osOn)
        }
        trySend(snapshot())
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                trySend(snapshot())
            }
        }
        val filter = IntentFilter(LocationManager.PROVIDERS_CHANGED_ACTION).apply {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                addAction(LocationManager.MODE_CHANGED_ACTION)
            }
        }
        ContextCompat.registerReceiver(
            context,
            receiver,
            filter,
            ContextCompat.RECEIVER_EXPORTED
        )
        awaitClose { context.unregisterReceiver(receiver) }
    }.distinctUntilChanged()

    companion object {
        private const val TAG = "GeoFallbackEngine"
        const val GPS_INTERVAL_MS = 10_000L
        const val ENFORCED_INTERVAL_MS = 30_000L
        private const val GPS_TIMEOUT_MS = 15_000L
        private const val GPS_RETRY_COOLDOWN_MS = 60_000L
        private const val EVAL_INTERVAL_MS = 5_000L
        private const val CACHED_SYNC_THROTTLE_MS = 60_000L
        private const val MANUAL_SELECTION_ACCURACY_METERS = 25f
    }
}
