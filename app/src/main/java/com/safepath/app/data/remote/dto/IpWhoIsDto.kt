package com.safepath.app.data.remote.dto

import com.google.gson.annotations.SerializedName

/**
 * Response schemas for free, zero-API-key HTTPS server-side IP geolocation fallbacks
 * (`https://ipwho.is/`, `https://get.geojs.io/`, and `https://freeipapi.com/`).
 */
data class IpWhoIsResponse(
    @SerializedName("success") val success: Boolean = false,
    @SerializedName("latitude") val latitude: Double? = null,
    @SerializedName("longitude") val longitude: Double? = null,
    @SerializedName("city") val city: String? = null,
    @SerializedName("region") val region: String? = null,
    @SerializedName("country") val country: String? = null
)

data class GeoJsResponse(
    @SerializedName("latitude") val latitude: String? = null,
    @SerializedName("longitude") val longitude: String? = null,
    @SerializedName("accuracy") val accuracyKm: Int? = null,
    @SerializedName("city") val city: String? = null
)

data class FreeIpApiResponse(
    @SerializedName("latitude") val latitude: Double? = null,
    @SerializedName("longitude") val longitude: Double? = null,
    @SerializedName("cityName") val cityName: String? = null
)
