package com.safepath.app.presentation.setup

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.safepath.app.domain.repository.DevicePreferencesRepository
import com.safepath.app.service.LocationTrackerService
import com.safepath.app.util.AppShortcutsManager
import com.safepath.app.util.PermissionHelper
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

data class ChildSetupUiState(
    val deviceId: String = "",
    val isTrackingActive: Boolean = false,
    val isPrivacyModeEnabled: Boolean = false,
    val geolocationApiKey: String = "",
    val hasForegroundLocation: Boolean = false,
    val hasBackgroundLocation: Boolean = false,
    val hasNotifications: Boolean = false,
    val isBatteryUnrestricted: Boolean = false
)

@HiltViewModel
class ChildSetupViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val preferencesRepository: DevicePreferencesRepository,
    private val appShortcutsManager: AppShortcutsManager
) : ViewModel() {

    private val refreshTick = MutableStateFlow(0)

    val uiState: StateFlow<ChildSetupUiState> = combine(
        preferencesRepository.deviceIdFlow,
        LocationTrackerService.isRunning,
        preferencesRepository.isPrivacyModeEnabledFlow,
        preferencesRepository.geolocationApiKeyFlow,
        refreshTick
    ) { deviceId, running, privacy, geoKey, _ ->
        ChildSetupUiState(
            deviceId = deviceId,
            isTrackingActive = running,
            isPrivacyModeEnabled = privacy || appShortcutsManager.isLauncherIconHidden(),
            geolocationApiKey = geoKey,
            hasForegroundLocation = PermissionHelper.hasForegroundLocationPermission(context),
            hasBackgroundLocation = PermissionHelper.hasBackgroundLocationPermission(context),
            hasNotifications = PermissionHelper.hasNotificationPermission(context),
            isBatteryUnrestricted = PermissionHelper.isIgnoringBatteryOptimizations(context)
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ChildSetupUiState())

    init {
        viewModelScope.launch { preferencesRepository.getOrGenerateDeviceId() }
    }

    fun refreshPermissions() { refreshTick.value += 1 }

    fun regenerateDeviceId() {
        viewModelScope.launch { preferencesRepository.regenerateDeviceId() }
    }

    fun togglePrivacyMode(enabled: Boolean) {
        viewModelScope.launch {
            preferencesRepository.setPrivacyModeEnabled(enabled)
            appShortcutsManager.setPrivacyMode(enabled)
        }
    }

    fun saveGeolocationApiKey(apiKey: String) {
        viewModelScope.launch { preferencesRepository.setGeolocationApiKey(apiKey) }
    }

    fun startSafetyNet() {
        if (PermissionHelper.hasForegroundLocationPermission(context)) {
            LocationTrackerService.start(context)
        }
    }

    fun stopSafetyNet() = LocationTrackerService.stop(context)
}
