package com.safepath.app.data.remote.api

import com.safepath.app.data.remote.dto.GoogleGeolocationRequest
import com.safepath.app.data.remote.dto.GoogleGeolocationResponse
import retrofit2.Response
import retrofit2.http.Body
import retrofit2.http.Headers
import retrofit2.http.POST
import retrofit2.http.Query

/**
 * Retrofit interface for Google's Geolocation API (`/geolocation/v1/geolocate`).
 * Only invoked when a non-empty key is configured via BuildConfig; otherwise
 * [com.safepath.app.data.location.NetworkLocationProvider] automatically uses
 * the zero-key BeaconDB endpoint and local RSSI fingerprint trilateration for free.
 */
interface GoogleGeolocationApiService {
    @Headers("Content-Type: application/json")
    @POST("geolocation/v1/geolocate")
    suspend fun geolocate(
        @Query("key") apiKey: String,
        @Body request: GoogleGeolocationRequest
    ): Response<GoogleGeolocationResponse>
}
