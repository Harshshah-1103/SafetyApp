package com.safepath.app.presentation.dashboard

import android.content.Context
import android.location.LocationManager
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.safepath.app.data.location.BatteryStatusProvider
import com.safepath.app.data.location.ConnectivityObserver
import com.safepath.app.data.location.GeoFallbackEngine
import com.safepath.app.domain.model.DeviceHealth
import com.safepath.app.domain.model.LocationPayload
import com.safepath.app.domain.model.LocationSource
import com.safepath.app.domain.model.TrackingState
import com.safepath.app.domain.repository.DevicePreferencesRepository
import com.safepath.app.domain.repository.LocationRepository
import com.safepath.app.domain.usecase.SyncPendingLocationsUseCase
import com.safepath.app.service.LocationTrackerService
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

data class ParentDashboardUiState(
    val latestLocation: LocationPayload? = null,
    val historyLast24h: List<LocationPayload> = emptyList(),
    val deviceHealth: DeviceHealth = DeviceHealth()
)

@HiltViewModel
class ParentDashboardViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    locationRepository: LocationRepository,
    preferencesRepository: DevicePreferencesRepository,
    geoFallbackEngine: GeoFallbackEngine,
    connectivityObserver: ConnectivityObserver,
    private val batteryStatusProvider: BatteryStatusProvider,
    private val syncPendingLocationsUseCase: SyncPendingLocationsUseCase
) : ViewModel() {

    private val locationStream = combine(
        locationRepository.observeLatestLocation(),
        locationRepository.observeLast24Hours(),
        locationRepository.observePendingCount()
    ) { latest, history, pending -> Triple(latest, history, pending) }

    private val telemetryStream = combine(
        geoFallbackEngine.trackingState,
        connectivityObserver.observeOnlineStatus(),
        LocationTrackerService.isRunning,
        preferencesRepository.deviceIdFlow
    ) { state, online, running, id -> Quad(state, online, running, id) }

    val uiState: StateFlow<ParentDashboardUiState> = combine(
        locationStream,
        telemetryStream
    ) { (latest, history, pending), telemetry ->
        val lm = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
        val gpsOn = lm?.isProviderEnabled(LocationManager.GPS_PROVIDER) == true

        ParentDashboardUiState(
            latestLocation = latest,
            historyLast24h = history,
            deviceHealth = DeviceHealth(
                deviceId = telemetry.deviceId,
                batteryLevel = latest?.batteryLevel ?: batteryStatusProvider.getBatteryPercentage(),
                isGpsEnabled = gpsOn,
                isOnline = telemetry.online,
                isServiceRunning = telemetry.running,
                activeSource = latest?.source ?: LocationSource.GPS,
                trackingState = telemetry.state,
                pendingSyncCount = pending
            )
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ParentDashboardUiState())

    fun forceSyncNow() {
        viewModelScope.launch { syncPendingLocationsUseCase() }
    }

    private data class Quad(
        val state: TrackingState,
        val online: Boolean,
        val running: Boolean,
        val deviceId: String
    )
}
