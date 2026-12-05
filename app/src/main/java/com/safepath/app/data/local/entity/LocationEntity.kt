package com.safepath.app.data.local.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey
import com.safepath.app.domain.model.LocationPayload
import com.safepath.app.domain.model.LocationSource
import com.safepath.app.domain.model.RawNetworkSignal

@Entity(tableName = "locations")
data class LocationEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    @ColumnInfo(name = "device_id") val deviceId: String,
    @ColumnInfo(name = "latitude") val latitude: Double,
    @ColumnInfo(name = "longitude") val longitude: Double,
    @ColumnInfo(name = "accuracy") val accuracy: Float,
    @ColumnInfo(name = "timestamp") val timestamp: Long,
    @ColumnInfo(name = "source") val source: LocationSource,
    @ColumnInfo(name = "battery_level") val batteryLevel: Int,
    @ColumnInfo(name = "raw_network_data") val rawNetworkData: List<RawNetworkSignal>,
    @ColumnInfo(name = "is_synced") val isSynced: Boolean = false
)

fun LocationEntity.toDomain() = LocationPayload(
    id, deviceId, latitude, longitude, accuracy, timestamp, source, batteryLevel, rawNetworkData, isSynced
)

fun LocationPayload.toEntity() = LocationEntity(
    id, deviceId, latitude, longitude, accuracy, timestamp, source, batteryLevel, rawNetworkData, isSynced
)
