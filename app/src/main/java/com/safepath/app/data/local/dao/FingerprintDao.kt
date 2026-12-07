package com.safepath.app.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.safepath.app.data.local.entity.FingerprintEntity

@Dao
interface FingerprintDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(items: List<FingerprintEntity>)

    @Query("SELECT * FROM radio_fingerprints WHERE signal_key IN (:keys) ORDER BY accuracy ASC, updated_at DESC LIMIT 1")
    suspend fun findBestMatch(keys: List<String>): FingerprintEntity?

    @Query("SELECT * FROM radio_fingerprints WHERE signal_key IN (:keys) ORDER BY accuracy ASC, updated_at DESC")
    suspend fun findAllMatches(keys: List<String>): List<FingerprintEntity>

    @Query("DELETE FROM radio_fingerprints WHERE signal_key NOT IN (SELECT signal_key FROM radio_fingerprints ORDER BY updated_at DESC LIMIT 1000)")
    suspend fun trimToLast1000()
}
