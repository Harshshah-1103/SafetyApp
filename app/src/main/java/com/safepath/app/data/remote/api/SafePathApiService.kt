package com.safepath.app.data.remote.api

import com.safepath.app.data.remote.dto.BatchUploadRequest
import com.safepath.app.data.remote.dto.LocationUploadDto
import com.safepath.app.data.remote.dto.LocationUploadResponse
import retrofit2.Response
import retrofit2.http.Body
import retrofit2.http.POST

interface SafePathApiService {
    @POST("api/v1/locations")
    suspend fun uploadLocation(@Body payload: LocationUploadDto): Response<LocationUploadResponse>

    @POST("api/v1/locations/batch")
    suspend fun uploadBatch(@Body batch: BatchUploadRequest): Response<LocationUploadResponse>
}
