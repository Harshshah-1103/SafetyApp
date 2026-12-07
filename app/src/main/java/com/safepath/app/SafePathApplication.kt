package com.safepath.app

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.os.Build
import androidx.hilt.work.HiltWorkerFactory
import androidx.work.Configuration
import com.safepath.app.service.LocationTrackerService
import dagger.hilt.android.HiltAndroidApp
import javax.inject.Inject

/**
 * Configures Hilt DI and custom WorkManager initialization for [com.safepath.app.worker.ServiceWatchdogWorker].
 */
@HiltAndroidApp
class SafePathApplication : Application(), Configuration.Provider {

    @Inject lateinit var workerFactory: HiltWorkerFactory

    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder()
            .setWorkerFactory(workerFactory)
            .build()

    override fun onCreate() {
        super.onCreate()
        registerSafetyChannel()
    }

    /**
     * Registers an IMPORTANCE_LOW channel so the persistent safety-net notification
     * remains unobtrusive (silent, no heads-up interruption).
     */
    private fun registerSafetyChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java) ?: return
            val channel = NotificationChannel(
                LocationTrackerService.NOTIFICATION_CHANNEL_ID,
                getString(R.string.notification_channel_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = getString(R.string.notification_channel_description)
                setShowBadge(false)
                enableLights(false)
                enableVibration(false)
            }
            val alertChannel = NotificationChannel(
                LocationTrackerService.ALERT_CHANNEL_ID,
                getString(R.string.notification_alert_channel_name),
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = getString(R.string.notification_alert_channel_description)
                setShowBadge(true)
            }
            nm.createNotificationChannel(channel)
            nm.createNotificationChannel(alertChannel)
        }
    }
}
