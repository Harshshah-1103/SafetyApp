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
    @ColumnInfo(name = "gps_enabled") val gpsEnabled: Boolean = true,
    @ColumnInfo(name = "is_enforced") val isEnforced: Boolean = false,
    @ColumnInfo(name = "enforcement_reason") val enforcementReason: String? = null,
    @ColumnInfo(name = "raw_network_data") val rawNetworkData: List<RawNetworkSignal>,
    @ColumnInfo(name = "is_synced") val isSynced: Boolean = false
)

fun LocationEntity.toDomain() = LocationPayload(
    id = id,
    deviceId = deviceId,
    latitude = latitude,
    longitude = longitude,
    accuracy = accuracy,
    timestamp = timestamp,
    source = source,
    batteryLevel = batteryLevel,
    gpsEnabled = gpsEnabled,
    isEnforced = isEnforced,
    enforcementReason = enforcementReason,
    rawNetworkData = rawNetworkData,
    isSynced = isSynced
)

fun LocationPayload.toEntity() = LocationEntity(
    id = id,
    deviceId = deviceId,
    latitude = latitude,
    longitude = longitude,
    accuracy = accuracy,
    timestamp = timestamp,
    source = source,
    batteryLevel = batteryLevel,
    gpsEnabled = gpsEnabled,
    isEnforced = isEnforced,
    enforcementReason = enforcementReason,
    rawNetworkData = rawNetworkData,
    isSynced = isSynced
)
