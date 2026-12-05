package com.safepath.app.data.remote.dto

import com.google.gson.annotations.SerializedName

/**
 * Request/response DTOs matching the official Google Geolocation API
 * (`POST https://www.googleapis.com/geolocation/v1/geolocate`) specification.
 *
 * `considerIp` defaults to `false` so Wi-Fi/Cell requests resolve solely from nearby
 * RF beacons rather than falling back to a coarse 25km+ ISP IP centroid.
 */
data class GoogleGeolocationRequest(
    @SerializedName("homeMobileCountryCode") val homeMobileCountryCode: Int? = null,
    @SerializedName("homeMobileNetworkCode") val homeMobileNetworkCode: Int? = null,
    @SerializedName("radioType") val radioType: String? = null,
    @SerializedName("carrier") val carrier: String? = null,
    @SerializedName("considerIp") val considerIp: Boolean = false,
    @SerializedName("cellTowers") val cellTowers: List<GoogleCellTower>? = null,
    @SerializedName("wifiAccessPoints") val wifiAccessPoints: List<GoogleWifiAccessPoint>? = null
)

data class GoogleWifiAccessPoint(
    @SerializedName("macAddress") val macAddress: String,
    @SerializedName("signalStrength") val signalStrength: Int? = null,
    @SerializedName("age") val age: Int? = null,
    @SerializedName("channel") val channel: Int? = null,
    @SerializedName("signalToNoiseRatio") val signalToNoiseRatio: Int? = null
)

data class GoogleCellTower(
    @SerializedName("cellId") val cellId: Long,
    @SerializedName("locationAreaCode") val locationAreaCode: Int,
    @SerializedName("mobileCountryCode") val mobileCountryCode: Int,
    @SerializedName("mobileNetworkCode") val mobileNetworkCode: Int,
    @SerializedName("age") val age: Int? = null,
    @SerializedName("signalStrength") val signalStrength: Int? = null,
    @SerializedName("timingAdvance") val timingAdvance: Int? = null
)

data class GoogleGeolocationResponse(
    @SerializedName("location") val location: GoogleGeolocationLatLng?,
    @SerializedName("accuracy") val accuracy: Double?
)

data class GoogleGeolocationLatLng(
    @SerializedName("lat") val lat: Double,
    @SerializedName("lng") val lng: Double
)
