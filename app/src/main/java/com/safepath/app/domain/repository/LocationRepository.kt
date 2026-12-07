package com.safepath.app.domain.repository

import com.safepath.app.domain.model.DeviceHealth
import com.safepath.app.domain.model.LocationPayload
import kotlinx.coroutines.flow.Flow

interface LocationRepository {
    suspend fun recordLocation(payload: LocationPayload): Long
    suspend fun syncLocationToBackend(payload: LocationPayload): Boolean
    suspend fun syncAllPending(): Int
    fun observeLast24Hours(nowMillis: Long = System.currentTimeMillis()): Flow<List<LocationPayload>>
    fun observeLatestLocation(): Flow<LocationPayload?>
    fun observePendingCount(): Flow<Int>
    suspend fun pruneOlderThan(cutoffMillis: Long)

    // Real-time Firestore cross-device observation & remote location-enable prompts
    suspend fun syncDeviceStatus(deviceId: String): Boolean
    suspend fun sendLocationEnableRequest(targetDeviceId: String): Boolean
    suspend fun acknowledgeLocationEnableRequest(ownDeviceId: String)
    fun observeLocationEnableRequest(deviceId: String): Flow<Long?>
    fun observeRemoteDeviceHealth(childDeviceId: String): Flow<DeviceHealth?>
    fun observeRemoteLast24Hours(childDeviceId: String): Flow<List<LocationPayload>>
    val cloudSyncErrorFlow: Flow<String?>
}
