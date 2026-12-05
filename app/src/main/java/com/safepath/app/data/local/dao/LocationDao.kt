package com.safepath.app.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.safepath.app.data.local.entity.LocationEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface LocationDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(entity: LocationEntity): Long

    @Query("SELECT * FROM locations WHERE is_synced = 0 AND (latitude != 0.0 OR longitude != 0.0) ORDER BY timestamp ASC")
    suspend fun getUnsyncedLocations(): List<LocationEntity>

    @Query("UPDATE locations SET is_synced = 1 WHERE id IN (:ids)")
    suspend fun markSynced(ids: List<Long>)

    @Query("SELECT * FROM locations WHERE timestamp >= :sinceMillis AND (latitude != 0.0 OR longitude != 0.0) ORDER BY timestamp DESC")
    fun observeSince(sinceMillis: Long): Flow<List<LocationEntity>>

    @Query("SELECT * FROM locations WHERE (latitude != 0.0 OR longitude != 0.0) ORDER BY timestamp DESC LIMIT 1")
    fun observeLatest(): Flow<LocationEntity?>

    @Query("SELECT * FROM locations WHERE (latitude != 0.0 OR longitude != 0.0) AND source != 'IP' ORDER BY timestamp DESC LIMIT 1")
    suspend fun getLatestValid(): LocationEntity?

    @Query("SELECT * FROM locations WHERE (latitude != 0.0 OR longitude != 0.0) AND source != 'IP' AND accuracy <= :maxAccuracy ORDER BY timestamp DESC LIMIT 1")
    suspend fun getLatestAccurate(maxAccuracy: Float = 500f): LocationEntity?

    @Query("SELECT * FROM locations WHERE source = 'GPS' AND (latitude != 0.0 OR longitude != 0.0) ORDER BY timestamp DESC LIMIT 1")
    suspend fun getLastKnownGps(): LocationEntity?

    @Query("SELECT COUNT(*) FROM locations WHERE is_synced = 0 AND (latitude != 0.0 OR longitude != 0.0)")
    fun observePendingCount(): Flow<Int>

    @Query("DELETE FROM locations WHERE timestamp < :cutoffMillis AND is_synced = 1")
    suspend fun deleteSyncedOlderThan(cutoffMillis: Long)

    @Query("DELETE FROM locations WHERE id NOT IN (SELECT id FROM locations ORDER BY timestamp DESC LIMIT 100)")
    suspend fun trimToLast100()
}
