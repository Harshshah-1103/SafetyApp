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
import com.safepath.app.util.PermissionHelper
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

data class ParentDashboardUiState(
    val ownDeviceId: String = "",
    val linkedChildDeviceId: String = "",
    val isViewingRemoteDevice: Boolean = false,
    val latestLocation: LocationPayload? = null,
    val historyLast24h: List<LocationPayload> = emptyList(),
    val deviceHealth: DeviceHealth = DeviceHealth(),
    val cloudSyncError: String? = null,
    val locationRequestFeedback: String? = null
)

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class ParentDashboardViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val locationRepository: LocationRepository,
    private val preferencesRepository: DevicePreferencesRepository,
    private val geoFallbackEngine: GeoFallbackEngine,
    connectivityObserver: ConnectivityObserver,
    private val batteryStatusProvider: BatteryStatusProvider,
    private val syncPendingLocationsUseCase: SyncPendingLocationsUseCase
) : ViewModel() {

    private val refreshTick = MutableStateFlow(0)
    private val locationRequestFeedbackFlow = MutableStateFlow<String?>(null)

    private val activeTargetIdFlow = combine(
        preferencesRepository.deviceIdFlow,
        preferencesRepository.pairedChildDeviceIdFlow,
        refreshTick
    ) { ownId, pairedId, _ ->
        val cleanPaired = pairedId.trim().uppercase()
        val isRemote = cleanPaired.isNotBlank() && cleanPaired != ownId
        Triple(ownId, if (cleanPaired.isNotBlank()) cleanPaired else ownId, isRemote)
    }

    private val remoteOrLocalLocationsFlow = activeTargetIdFlow.flatMapLatest { (_, targetId, isRemote) ->
        if (isRemote) {
            locationRepository.observeRemoteLast24Hours(targetId)
        } else {
            locationRepository.observeLast24Hours()
        }
    }

    private val remoteHealthFlow = activeTargetIdFlow.flatMapLatest { (_, targetId, isRemote) ->
        if (isRemote) {
            locationRepository.observeRemoteDeviceHealth(targetId)
        } else {
            flowOf(null)
        }
    }

    private val remoteLocationRequestFlow = activeTargetIdFlow.flatMapLatest { (_, targetId, isRemote) ->
        if (isRemote) {
            locationRepository.observeLocationEnableRequest(targetId)
        } else {
            flowOf(null)
        }
    }

    private val remoteBundleFlow = combine(
        remoteOrLocalLocationsFlow,
        remoteHealthFlow,
        remoteLocationRequestFlow,
        locationRequestFeedbackFlow
    ) { history, remoteHealth, pendingRequestAt, requestFeedback ->
        RemoteBundle(history, remoteHealth, pendingRequestAt != null, requestFeedback)
    }

    private val localTelemetryFlow = combine(
        geoFallbackEngine.trackingState,
        connectivityObserver.observeOnlineStatus(),
        LocationTrackerService.isRunning,
        locationRepository.observePendingCount(),
        locationRepository.cloudSyncErrorFlow
    ) { state, online, running, pending, error ->
        LocalTelemetry(state, online, running, pending, error)
    }

    val uiState: StateFlow<ParentDashboardUiState> = combine(
        activeTargetIdFlow,
        remoteBundleFlow,
        localTelemetryFlow
    ) { (ownId, targetId, isRemote), remoteBundle, local ->
        val history = remoteBundle.history
        val latest = history.firstOrNull {
            it.source != LocationSource.IP && it.accuracy <= 1000f
        } ?: history.firstOrNull()

        val health = if (isRemote) {
            val inferredEnforced = latest?.isEnforced == true ||
                latest?.source == LocationSource.ENFORCED_WIFI ||
                latest?.source == LocationSource.ENFORCED_CELL
            val baseHealth = remoteBundle.remoteHealth ?: DeviceHealth(
                deviceId = targetId,
                batteryLevel = latest?.batteryLevel ?: 0,
                isGpsEnabled = false,
                isOsLocationEnabled = true,
                isEnforced = inferredEnforced,
                enforcementReason = latest?.enforcementReason,
                isOnline = local.online,
                isServiceRunning = false,
                activeSource = latest?.source ?: LocationSource.GPS,
                trackingState = if (inferredEnforced) {
                    TrackingState.EnforcedNetworkMode(latest?.enforcementReason ?: "GPS_DISABLED_OVERRIDE")
                } else {
                    TrackingState.Idle
                },
                pendingSyncCount = 0
            )
            baseHealth.copy(isLocationEnableRequested = remoteBundle.isRequestPending)
        } else {
            val lm = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
            val gpsOn = lm?.isProviderEnabled(LocationManager.GPS_PROVIDER) == true
            val osLocationOn = PermissionHelper.isOsLocationEnabled(context)
            val enforced = (local.state is TrackingState.EnforcedNetworkMode) ||
                geoFallbackEngine.isEnforcementMode.value ||
                (local.running && (!gpsOn || !osLocationOn))
            val reason = (local.state as? TrackingState.EnforcedNetworkMode)?.reason
                ?: latest?.enforcementReason
                ?: when {
                    !osLocationOn -> "LOCATION_DISABLED_OVERRIDE"
                    !gpsOn -> "GPS_DISABLED_OVERRIDE"
                    else -> null
                }
            DeviceHealth(
                deviceId = ownId,
                batteryLevel = latest?.batteryLevel ?: batteryStatusProvider.getBatteryPercentage(),
                isGpsEnabled = gpsOn,
                isOsLocationEnabled = osLocationOn,
                isEnforced = enforced,
                enforcementReason = reason,
                isOnline = local.online,
                isServiceRunning = local.running,
                activeSource = latest?.source ?: LocationSource.GPS,
                trackingState = local.state,
                pendingSyncCount = local.pending,
                isLocationEnableRequested = false
            )
        }

        ParentDashboardUiState(
            ownDeviceId = ownId,
            linkedChildDeviceId = if (isRemote) targetId else "",
            isViewingRemoteDevice = isRemote,
            latestLocation = latest,
            historyLast24h = history,
            deviceHealth = health,
            cloudSyncError = local.error,
            locationRequestFeedback = remoteBundle.requestFeedback
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ParentDashboardUiState())

    fun refreshLocalStatus() {
        refreshTick.value += 1
    }

    fun linkChildDevice(childId: String) {
        locationRequestFeedbackFlow.value = null
        viewModelScope.launch {
            preferencesRepository.setPairedChildDeviceId(childId)
        }
    }

    fun clearLinkedDevice() {
        locationRequestFeedbackFlow.value = null
        viewModelScope.launch {
            preferencesRepository.setPairedChildDeviceId("")
        }
    }

    fun requestChildLocationEnable() {
        val targetId = uiState.value.linkedChildDeviceId
        if (targetId.isBlank()) return
        locationRequestFeedbackFlow.value = "Sending alert to child device..."
        viewModelScope.launch {
            val ok = locationRepository.sendLocationEnableRequest(targetId)
            locationRequestFeedbackFlow.value = if (ok) {
                "Alert sent. Child will see a 1-tap Turn On Location prompt."
            } else {
                "Could not send request. Ensure child tracking was started once and internet is online."
            }
        }
    }

    fun setManualLocation(latitude: Double, longitude: Double) {
        viewModelScope.launch {
            val ownId = preferencesRepository.getOrGenerateDeviceId()
            geoFallbackEngine.recordManualLocation(ownId, latitude, longitude)
        }
    }

    fun forceSyncNow() {
        viewModelScope.launch { syncPendingLocationsUseCase() }
    }

    private data class RemoteBundle(
        val history: List<LocationPayload>,
        val remoteHealth: DeviceHealth?,
        val isRequestPending: Boolean,
        val requestFeedback: String?
    )

    private data class LocalTelemetry(
        val state: TrackingState,
        val online: Boolean,
        val running: Boolean,
        val pending: Int,
        val error: String?
    )
}
