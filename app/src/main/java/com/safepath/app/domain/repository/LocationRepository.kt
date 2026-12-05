package com.safepath.app.domain.repository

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
}
