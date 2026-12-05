package com.safepath.app.domain.usecase

import com.safepath.app.domain.repository.LocationRepository
import javax.inject.Inject

/**
 * Flushes offline-cached Room locations when connectivity returns and prunes synced rows >24h.
 */
class SyncPendingLocationsUseCase @Inject constructor(
    private val locationRepository: LocationRepository
) {
    suspend operator fun invoke(): Int {
        val synced = locationRepository.syncAllPending()
        locationRepository.pruneOlderThan(System.currentTimeMillis() - 24 * 60 * 60 * 1000L)
        return synced
    }
}
