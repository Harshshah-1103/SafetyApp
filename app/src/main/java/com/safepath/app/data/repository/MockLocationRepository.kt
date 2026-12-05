package com.safepath.app.data.repository

import android.util.Log
import com.safepath.app.data.local.dao.LocationDao
import com.safepath.app.data.local.entity.toDomain
import com.safepath.app.data.local.entity.toEntity
import com.safepath.app.data.remote.api.SafePathApiService
import com.safepath.app.data.remote.dto.BatchUploadRequest
import com.safepath.app.data.remote.dto.toDto
import com.safepath.app.domain.model.LocationPayload
import com.safepath.app.domain.repository.LocationRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Offline-first repository writing every fix to Room before attempting Retrofit sync.
 */
@Singleton
class MockLocationRepository @Inject constructor(
    private val locationDao: LocationDao,
    private val apiService: SafePathApiService
) : LocationRepository {

    override suspend fun recordLocation(payload: LocationPayload): Long =
        locationDao.insert(payload.toEntity())

    override suspend fun syncLocationToBackend(payload: LocationPayload): Boolean {
        return try {
            val response = apiService.uploadLocation(payload.toDto())
            if (response.isSuccessful) {
                if (payload.id > 0L) locationDao.markSynced(listOf(payload.id))
                true
            } else {
                false
            }
        } catch (e: Exception) {
            Log.w(TAG, "Deferred upload: ${e.message}")
            false
        }
    }

    override suspend fun syncAllPending(): Int {
        val pending = locationDao.getUnsyncedLocations()
        if (pending.isEmpty()) return 0
        return try {
            val response = apiService.uploadBatch(
                BatchUploadRequest(pending.map { it.toDomain().toDto() })
            )
            if (response.isSuccessful) {
                locationDao.markSynced(pending.map { it.id })
                pending.size
            } else {
                0
            }
        } catch (e: Exception) {
            Log.w(TAG, "Batch sync deferred: ${e.message}")
            0
        }
    }

    override fun observeLast24Hours(nowMillis: Long): Flow<List<LocationPayload>> =
        locationDao.observeSince(nowMillis - 24 * 60 * 60 * 1000L)
            .map { list -> list.map { it.toDomain() } }

    override fun observeLatestLocation(): Flow<LocationPayload?> =
        locationDao.observeLatest().map { it?.toDomain() }

    override fun observePendingCount(): Flow<Int> = locationDao.observePendingCount()

    override suspend fun pruneOlderThan(cutoffMillis: Long) =
        locationDao.deleteSyncedOlderThan(cutoffMillis)

    companion object {
        private const val TAG = "MockLocationRepo"
    }
}
