package com.safepath.app.data.remote.api

import com.safepath.app.data.remote.dto.FreeIpApiResponse
import com.safepath.app.data.remote.dto.GeoJsResponse
import com.safepath.app.data.remote.dto.IpWhoIsResponse
import retrofit2.Response
import retrofit2.http.GET
import retrofit2.http.Headers
import retrofit2.http.Url

/**
 * Zero-key HTTPS server-side IP geolocation fallbacks used strictly when GPS, Fused,
 * Wi-Fi, Cell, and recent Cached location sources are unavailable.
 */
interface IpGeolocationApiService {
    @Headers("User-Agent: SafePathAndroid/1.0")
    @GET(".")
    suspend fun geolocateIp(): Response<IpWhoIsResponse>

    @Headers("User-Agent: SafePathAndroid/1.0")
    @GET
    suspend fun geolocateGeoJs(@Url url: String = "https://get.geojs.io/v1/ip/geo.json"): Response<GeoJsResponse>

    @Headers("User-Agent: SafePathAndroid/1.0")
    @GET
    suspend fun geolocateFreeIpApi(@Url url: String = "https://freeipapi.com/api/json"): Response<FreeIpApiResponse>
}
