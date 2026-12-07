package com.safepath.app.domain.model

data class DeviceHealth(
    val deviceId: String = "",
    val batteryLevel: Int = 100,
    val isGpsEnabled: Boolean = false,
    val isOsLocationEnabled: Boolean = true,
    val isEnforced: Boolean = false,
    val enforcementReason: String? = null,
    val isOnline: Boolean = true,
    val isServiceRunning: Boolean = false,
    val activeSource: LocationSource = LocationSource.GPS,
    val trackingState: TrackingState = TrackingState.Idle,
    val pendingSyncCount: Int = 0,
    val isLocationEnableRequested: Boolean = false
)
