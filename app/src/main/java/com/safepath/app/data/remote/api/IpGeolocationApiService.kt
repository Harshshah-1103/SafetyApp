package com.safepath.app.data.remote.api

import com.safepath.app.data.remote.dto.IpWhoIsResponse
import retrofit2.Response
import retrofit2.http.GET
import retrofit2.http.Headers

/**
 * Zero-key HTTPS server-side IP geolocation fallback used strictly when GPS, Fused,
 * Wi-Fi, Cell, and recent Cached location sources are unavailable.
 */
interface IpGeolocationApiService {
    @Headers("User-Agent: SafePathAndroid/1.0")
    @GET(".")
    suspend fun geolocateIp(): Response<IpWhoIsResponse>
}
