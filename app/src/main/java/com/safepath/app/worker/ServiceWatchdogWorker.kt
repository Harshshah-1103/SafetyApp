package com.safepath.app.worker

import android.content.Context
import android.util.Log
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.safepath.app.domain.repository.DevicePreferencesRepository
import com.safepath.app.domain.usecase.SyncPendingLocationsUseCase
import com.safepath.app.service.LocationTrackerService
import com.safepath.app.util.PermissionHelper
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject

/**
 * 15-minute PeriodicWorkRequest watchdog that resurrects [LocationTrackerService]
 * if killed by OEM power managers and flushes any pending offline Room queue.
 */
@HiltWorker
class ServiceWatchdogWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted workerParams: WorkerParameters,
    private val preferencesRepository: DevicePreferencesRepository,
    private val syncPendingLocationsUseCase: SyncPendingLocationsUseCase
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result {
        if (!preferencesRepository.isTrackingEnabledSnapshot()) return Result.success()

        if (!LocationTrackerService.isRunning.value &&
            PermissionHelper.hasForegroundLocationPermission(applicationContext)
        ) {
            runCatching { LocationTrackerService.start(applicationContext) }
                .onFailure { Log.w(TAG, "Watchdog restart deferred: ${it.message}") }
        }
        runCatching { syncPendingLocationsUseCase() }
        return Result.success()
    }

    companion object {
        private const val TAG = "ServiceWatchdogWorker"
        const val PERIODIC_WORK_NAME = "safepath_service_watchdog"
    }
}
