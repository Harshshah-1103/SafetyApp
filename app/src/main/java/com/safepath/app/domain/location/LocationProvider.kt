package com.safepath.app.domain.location

import com.safepath.app.domain.model.LocationPayload
import com.safepath.app.domain.model.LocationSource
import kotlinx.coroutines.flow.Flow

/**
 * Strategy contract for Geo-Fallback location providers.
 */
interface LocationProvider {
    val providerSource: LocationSource
    fun isAvailable(): Boolean
    fun observeLocationUpdates(deviceId: String, intervalMillis: Long): Flow<LocationPayload>
}
