package com.safepath.app.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.safepath.app.domain.repository.DevicePreferencesRepository
import com.safepath.app.service.LocationTrackerService
import com.safepath.app.util.PermissionHelper
import com.safepath.app.worker.WatchdogScheduler
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import javax.inject.Inject

@AndroidEntryPoint
class BootReceiver : BroadcastReceiver() {

    @Inject lateinit var preferencesRepository: DevicePreferencesRepository
    @Inject lateinit var watchdogScheduler: WatchdogScheduler

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action !in setOf(
                Intent.ACTION_BOOT_COMPLETED,
                "android.intent.action.QUICKBOOT_POWERON",
                Intent.ACTION_MY_PACKAGE_REPLACED
            )
        ) return

        val pendingResult = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                if (preferencesRepository.isTrackingEnabledSnapshot() &&
                    PermissionHelper.hasForegroundLocationPermission(context)
                ) {
                    watchdogScheduler.scheduleWatchdog()
                    runCatching { LocationTrackerService.start(context) }
                        .onFailure { watchdogScheduler.triggerImmediateCheck() }
                }
            } finally {
                pendingResult.finish()
            }
        }
    }
}
