package com.safepath.app.data.remote.dto

import com.google.gson.annotations.SerializedName
import com.safepath.app.domain.model.LocationPayload

data class RawNetworkSignalDto(
    @SerializedName("type") val type: String,
    @SerializedName("identifier") val identifier: String,
    @SerializedName("signal_dbm") val signalStrengthDbm: Int,
    @SerializedName("metadata") val metadata: String
)

data class LocationUploadDto(
    @SerializedName("device_id") val deviceId: String,
    @SerializedName("latitude") val latitude: Double,
    @SerializedName("longitude") val longitude: Double,
    @SerializedName("accuracy") val accuracy: Float,
    @SerializedName("timestamp") val timestamp: Long,
    @SerializedName("source") val source: String,
    @SerializedName("battery_level") val batteryLevel: Int,
    @SerializedName("gps_enabled") val gpsEnabled: Boolean,
    @SerializedName("raw_network_data") val rawNetworkData: List<RawNetworkSignalDto>
)

data class BatchUploadRequest(@SerializedName("locations") val locations: List<LocationUploadDto>)

data class LocationUploadResponse(
    @SerializedName("accepted") val accepted: Int,
    @SerializedName("server_time") val serverTime: Long
)

fun LocationPayload.toDto() = LocationUploadDto(
    deviceId = deviceId,
    latitude = latitude,
    longitude = longitude,
    accuracy = accuracy,
    timestamp = timestamp,
    source = source.name,
    batteryLevel = batteryLevel,
    gpsEnabled = gpsEnabled,
    rawNetworkData = rawNetworkData.map {
        RawNetworkSignalDto(it.type.name, it.identifier, it.signalStrengthDbm, it.metadata)
    }
)
