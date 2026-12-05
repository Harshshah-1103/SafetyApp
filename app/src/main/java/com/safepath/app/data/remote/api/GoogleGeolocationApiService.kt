package com.safepath.app.data.remote.api

import com.safepath.app.data.remote.dto.GoogleGeolocationRequest
import com.safepath.app.data.remote.dto.GoogleGeolocationResponse
import retrofit2.Response
import retrofit2.http.Body
import retrofit2.http.Headers
import retrofit2.http.POST
import retrofit2.http.Query

interface GoogleGeolocationApiService {
    @Headers(
        "Content-Type: application/json",
        "X-Goog-Maps-Solution-ID: gmp_mcp_codeassist_v1_aistudio"
    )
    @POST("geolocation/v1/geolocate")
    suspend fun geolocate(
        @Query("key") apiKey: String,
        @Body request: GoogleGeolocationRequest
    ): Response<GoogleGeolocationResponse>
}
