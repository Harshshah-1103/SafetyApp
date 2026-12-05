package com.safepath.app.data.remote.api

import com.safepath.app.data.remote.dto.BeaconDbRequest
import com.safepath.app.data.remote.dto.BeaconDbResponse
import retrofit2.Response
import retrofit2.http.Body
import retrofit2.http.Headers
import retrofit2.http.POST

interface BeaconDbApiService {
    @Headers(
        "Content-Type: application/json",
        "User-Agent: SafePathAndroid/1.0"
    )
    @POST("v1/geolocate")
    suspend fun geolocate(@Body request: BeaconDbRequest): Response<BeaconDbResponse>
}
