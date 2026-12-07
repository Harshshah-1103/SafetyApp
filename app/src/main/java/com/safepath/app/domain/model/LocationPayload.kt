package com.safepath.app.domain.model

data class LocationPayload(
    val id: Long = 0L,
    val deviceId: String,
    val latitude: Double,
    val longitude: Double,
    val accuracy: Float,
    val timestamp: Long,
    val source: LocationSource,
    val batteryLevel: Int,
    val gpsEnabled: Boolean = true,
    val isEnforced: Boolean = false,
    val enforcementReason: String? = null,
    val rawNetworkData: List<RawNetworkSignal>,
    val isSynced: Boolean = false
)
