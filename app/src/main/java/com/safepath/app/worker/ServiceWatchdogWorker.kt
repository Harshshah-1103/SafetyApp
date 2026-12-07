package com.safepath.app.worker

import android.content.Context
import android.location.LocationManager
import android.util.Log
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.safepath.app.data.location.GeoFallbackEngine
import com.safepath.app.domain.repository.DevicePreferencesRepository
import com.safepath.app.domain.usecase.SyncPendingLocationsUseCase
import com.safepath.app.service.LocationTrackerService
import com.safepath.app.util.PermissionHelper
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject

/**
 * 15-minute PeriodicWorkRequest watchdog that resurrects [LocationTrackerService]
 * if killed by OEM power managers, verifies the Enforcement Mode Wi-Fi/Cell polling
 * loop stays active when GPS is off, and flushes any pending offline Room queue.
 */
@HiltWorker
class ServiceWatchdogWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted workerParams: WorkerParameters,
    private val preferencesRepository: DevicePreferencesRepository,
    private val geoFallbackEngine: GeoFallbackEngine,
    private val syncPendingLocationsUseCase: SyncPendingLocationsUseCase
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result {
        if (!preferencesRepository.isTrackingEnabledSnapshot()) return Result.success()

        val hasForeground = PermissionHelper.hasForegroundLocationPermission(applicationContext)
        val lm = applicationContext.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
        val gpsOff = lm?.let { runCatching { !it.isProviderEnabled(LocationManager.GPS_PROVIDER) }.getOrDefault(true) } ?: true

        if ((!LocationTrackerService.isRunning.value || !geoFallbackEngine.isLoopActive()) && hasForeground) {
            runCatching { LocationTrackerService.start(applicationContext) }
                .onFailure { Log.w(TAG, "Watchdog restart deferred: ${it.message}") }
        } else if (gpsOff || LocationTrackerService.isEnforcementMode.value || geoFallbackEngine.isEnforcementMode.value) {
            // Keep Enforcement Mode Wi-Fi/Cell polling active even while GPS is disabled
            geoFallbackEngine.requestImmediateRefresh()
        }

        runCatching { syncPendingLocationsUseCase() }
        return Result.success()
    }

    companion object {
        private const val TAG = "ServiceWatchdogWorker"
        const val PERIODIC_WORK_NAME = "safepath_service_watchdog"
    }
}
