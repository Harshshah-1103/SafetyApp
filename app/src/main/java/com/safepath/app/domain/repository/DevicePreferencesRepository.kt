package com.safepath.app.domain.repository

import kotlinx.coroutines.flow.Flow

interface DevicePreferencesRepository {
    val deviceIdFlow: Flow<String>
    val pairedChildDeviceIdFlow: Flow<String>
    val isTrackingEnabledFlow: Flow<Boolean>
    val isPrivacyModeEnabledFlow: Flow<Boolean>

    suspend fun getOrGenerateDeviceId(): String
    suspend fun regenerateDeviceId(): String
    suspend fun setPairedChildDeviceId(deviceId: String)
    suspend fun setTrackingEnabled(enabled: Boolean)
    suspend fun setPrivacyModeEnabled(enabled: Boolean)
    suspend fun isTrackingEnabledSnapshot(): Boolean
}
