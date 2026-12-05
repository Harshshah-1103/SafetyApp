package com.safepath.app.data.remote.dto

import com.google.gson.annotations.SerializedName

/**
 * Request payload strictly formatted for Google Maps Platform Geolocation API
 * (`POST https://www.googleapis.com/geolocation/v1/geolocate`).
 *
 * `considerIp` defaults to false here so Wi-Fi/Cell calls never silently fall back
 * to a coarse 25 km ISP IP estimate when radio signals do not match.
 */
data class GoogleGeolocationRequest(
    @SerializedName("homeMobileCountryCode") val homeMobileCountryCode: Int? = null,
    @SerializedName("homeMobileNetworkCode") val homeMobileNetworkCode: Int? = null,
    @SerializedName("radioType") val radioType: String? = null,
    @SerializedName("carrier") val carrier: String? = null,
    @SerializedName("considerIp") val considerIp: Boolean = false,
    @SerializedName("cellTowers") val cellTowers: List<GoogleCellTowerDto>? = null,
    @SerializedName("wifiAccessPoints") val wifiAccessPoints: List<GoogleWifiAccessPointDto>? = null
)

data class GoogleWifiAccessPointDto(
    @SerializedName("macAddress") val macAddress: String,
    @SerializedName("signalStrength") val signalStrength: Int? = null,
    @SerializedName("age") val age: Int? = null,
    @SerializedName("channel") val channel: Int? = null,
    @SerializedName("signalToNoiseRatio") val signalToNoiseRatio: Int? = null
)

data class GoogleCellTowerDto(
    @SerializedName("cellId") val cellId: Long? = null,
    @SerializedName("newRadioCellId") val newRadioCellId: Long? = null,
    @SerializedName("locationAreaCode") val locationAreaCode: Int? = null,
    @SerializedName("mobileCountryCode") val mobileCountryCode: Int? = null,
    @SerializedName("mobileNetworkCode") val mobileNetworkCode: Int? = null,
    @SerializedName("age") val age: Int? = null,
    @SerializedName("signalStrength") val signalStrength: Int? = null,
    @SerializedName("timingAdvance") val timingAdvance: Int? = null
)

data class GoogleGeolocationResponse(
    @SerializedName("location") val location: GoogleLatLngDto?,
    @SerializedName("accuracy") val accuracy: Double?
)

data class GoogleLatLngDto(
    @SerializedName("lat") val lat: Double,
    @SerializedName("lng") val lng: Double
)
