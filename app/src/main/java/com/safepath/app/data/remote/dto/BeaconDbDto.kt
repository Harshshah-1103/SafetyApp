package com.safepath.app.data.remote.dto

import com.google.gson.annotations.SerializedName

/**
 * Free, open-source, zero-API-key Ichnaea/MLS-compatible payload for BeaconDB
 * (`POST https://api.beacondb.net/v1/geolocate`).
 *
 * `considerIp` is set to false so BeaconDB only resolves nearby Wi-Fi/Cell beacons
 * and never falls back to a coarse ISP IP estimate.
 */
data class BeaconDbRequest(
    @SerializedName("considerIp") val considerIp: Boolean = false,
    @SerializedName("wifiAccessPoints") val wifiAccessPoints: List<BeaconDbWifiAp>? = null,
    @SerializedName("cellTowers") val cellTowers: List<BeaconDbCellTower>? = null
)

data class BeaconDbWifiAp(
    @SerializedName("macAddress") val macAddress: String,
    @SerializedName("signalStrength") val signalStrength: Int? = null,
    @SerializedName("channel") val channel: Int? = null,
    @SerializedName("age") val age: Int? = null
)

data class BeaconDbCellTower(
    @SerializedName("radioType") val radioType: String,
    @SerializedName("mobileCountryCode") val mobileCountryCode: Int,
    @SerializedName("mobileNetworkCode") val mobileNetworkCode: Int,
    @SerializedName("locationAreaCode") val locationAreaCode: Int,
    @SerializedName("cellId") val cellId: Long,
    @SerializedName("signalStrength") val signalStrength: Int? = null,
    @SerializedName("age") val age: Int? = null
)

data class BeaconDbResponse(
    @SerializedName("location") val location: BeaconDbLatLng?,
    @SerializedName("accuracy") val accuracy: Double?
)

data class BeaconDbLatLng(
    @SerializedName("lat") val lat: Double,
    @SerializedName("lng") val lng: Double
)
