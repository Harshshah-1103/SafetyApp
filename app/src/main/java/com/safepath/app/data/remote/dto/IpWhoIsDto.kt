package com.safepath.app.data.remote.dto

import com.google.gson.annotations.SerializedName

/**
 * Response schema for zero-key HTTPS server-side IP geolocation fallback (`https://ipwho.is/`).
 */
data class IpWhoIsResponse(
    @SerializedName("success") val success: Boolean = false,
    @SerializedName("latitude") val latitude: Double? = null,
    @SerializedName("longitude") val longitude: Double? = null,
    @SerializedName("city") val city: String? = null,
    @SerializedName("region") val region: String? = null,
    @SerializedName("country") val country: String? = null
)
