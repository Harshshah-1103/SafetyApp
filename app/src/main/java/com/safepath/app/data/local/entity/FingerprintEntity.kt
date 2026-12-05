package com.safepath.app.data.local.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "radio_fingerprints")
data class FingerprintEntity(
    @PrimaryKey @ColumnInfo(name = "signal_key") val signalKey: String,
    @ColumnInfo(name = "latitude") val latitude: Double,
    @ColumnInfo(name = "longitude") val longitude: Double,
    @ColumnInfo(name = "accuracy") val accuracy: Float,
    @ColumnInfo(name = "updated_at") val updatedAt: Long
)
