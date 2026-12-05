package com.safepath.app.data.location

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.location.LocationManager
import android.util.Log
import com.safepath.app.domain.location.LocationProvider
import com.safepath.app.domain.model.LocationPayload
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
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Strategy Pattern coordinator implementing SafePath's 3-state Geo-Fallback Engine:
 * 1. GPS Active -> [GpsLocationProvider] (10s interval).
 * 2. GPS Disabled / Timed Out -> [NetworkLocationProvider] (Wi-Fi BSSID + Cell ID).
 * 3. Offline -> Writes every fix to Room DB first and flushes automatically when online.
 */
@Singleton
class GeoFallbackEngine @Inject constructor(
    @ApplicationContext private val context: Context,
    private val gpsProvider: GpsLocationProvider,
    private val networkProvider: NetworkLocationProvider,
    private val connectivityObserver: ConnectivityObserver,
    private val locationRepository: LocationRepository,
    private val syncPendingLocationsUseCase: SyncPendingLocationsUseCase
) {
    private val _trackingState = MutableStateFlow<TrackingState>(TrackingState.Idle)
    val trackingState: StateFlow<TrackingState> = _trackingState.asStateFlow()

    @Volatile
    private var currentStrategy: LocationProvider = gpsProvider
    private var engineJob: Job? = null
    private var lastGpsFixTimestamp: Long = 0L

    @OptIn(ExperimentalCoroutinesApi::class)
    fun start(scope: CoroutineScope, deviceId: String) {
        if (engineJob?.isActive == true) return

        engineJob = scope.launch {
            val useGpsStrategy = MutableStateFlow(gpsProvider.isAvailable())

            launch {
                observeGpsHardwareChanges().collect { gpsEnabled ->
                    if (gpsEnabled) lastGpsFixTimestamp = System.currentTimeMillis()
                    useGpsStrategy.value = gpsEnabled
                }
            }

            launch {
                while (isActive) {
                    delay(EVAL_INTERVAL_MS)
                    if (!gpsProvider.isAvailable()) {
                        useGpsStrategy.value = false
                    } else if (useGpsStrategy.value) {
                        val elapsed = System.currentTimeMillis() - lastGpsFixTimestamp
                        if (lastGpsFixTimestamp > 0L && elapsed > GPS_TIMEOUT_MS) {
                            Log.w(TAG, "GPS stalled ${elapsed}ms; failing over to NetworkLocationProvider")
                            useGpsStrategy.value = false
                        }
                    } else {
                        lastGpsFixTimestamp = System.currentTimeMillis()
                        useGpsStrategy.value = true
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

            useGpsStrategy
                .flatMapLatest { shouldUseGps ->
                    currentStrategy = if (shouldUseGps && gpsProvider.isAvailable()) {
                        gpsProvider
                    } else {
                        networkProvider
                    }
                    val interval = if (currentStrategy === gpsProvider) GPS_INTERVAL_MS else FALLBACK_INTERVAL_MS
                    updateState(online = connectivityObserver.isCurrentlyOnline(), pending = 0)
                    currentStrategy.observeLocationUpdates(deviceId, interval)
                }
                .collect { payload -> handleIncomingFix(payload) }
        }
    }

    fun stop() {
        engineJob?.cancel()
        engineJob = null
        _trackingState.value = TrackingState.Idle
    }

    private suspend fun handleIncomingFix(payload: LocationPayload) {
        if (payload.latitude == 0.0 && payload.longitude == 0.0) {
            Log.w(TAG, "Ignoring 0.0/0.0 placeholder fix; preserving last valid coordinate")
            return
        }
        if (currentStrategy === gpsProvider) lastGpsFixTimestamp = System.currentTimeMillis()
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
            else -> TrackingState.NetworkFallback(
                if (gpsProvider.isAvailable()) "Weak GPS signal" else "GPS disabled"
            )
        }
    }

    private fun observeGpsHardwareChanges(): Flow<Boolean> = callbackFlow {
        trySend(gpsProvider.isAvailable())
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                trySend(gpsProvider.isAvailable())
            }
        }
        context.registerReceiver(receiver, IntentFilter(LocationManager.PROVIDERS_CHANGED_ACTION))
        awaitClose { context.unregisterReceiver(receiver) }
    }.distinctUntilChanged()

    companion object {
        private const val TAG = "GeoFallbackEngine"
        const val GPS_INTERVAL_MS = 10_000L
        const val FALLBACK_INTERVAL_MS = 20_000L
        private const val GPS_TIMEOUT_MS = 25_000L
        private const val EVAL_INTERVAL_MS = 10_000L
    }
}
