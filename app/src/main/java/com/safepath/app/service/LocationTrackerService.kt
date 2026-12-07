package com.safepath.app.service

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.location.LocationManager
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.safepath.app.R
import com.safepath.app.data.location.GeoFallbackEngine
import com.safepath.app.domain.repository.DevicePreferencesRepository
import com.safepath.app.domain.repository.LocationRepository
import com.safepath.app.presentation.setup.ChildSetupActivity
import com.safepath.app.util.PermissionHelper
import com.safepath.app.worker.WatchdogScheduler
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Persistent Foreground Service anchored with [START_STICKY] and backed by
 * [com.safepath.app.worker.ServiceWatchdogWorker].
 */
@AndroidEntryPoint
class LocationTrackerService : Service() {

    @Inject lateinit var geoFallbackEngine: GeoFallbackEngine
    @Inject lateinit var preferencesRepository: DevicePreferencesRepository
    @Inject lateinit var locationRepository: LocationRepository
    @Inject lateinit var watchdogScheduler: WatchdogScheduler

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelfCleanly()
            return START_NOT_STICKY
        }
        if (!PermissionHelper.hasForegroundLocationPermission(this)) {
            stopSelf()
            return START_NOT_STICKY
        }

        val fgsType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
        } else 0
        ServiceCompat.startForeground(this, NOTIFICATION_ID, buildNotification(enforced = false), fgsType)
        _isRunning.value = true

        serviceScope.launch {
            preferencesRepository.setTrackingEnabled(true)
            val deviceId = preferencesRepository.getOrGenerateDeviceId()
            watchdogScheduler.scheduleWatchdog()
            locationRepository.syncDeviceStatus(deviceId)
            geoFallbackEngine.start(serviceScope, deviceId)

            launch {
                geoFallbackEngine.isEnforcementMode.collect { enforced ->
                    _isEnforcementMode.value = enforced
                    getSystemService(NotificationManager::class.java)
                        ?.notify(NOTIFICATION_ID, buildNotification(enforced))
                }
            }

            combine(
                locationRepository.observeLocationEnableRequest(deviceId),
                observeOsLocationState()
            ) { requestedAt, osLocationOn ->
                Pair(requestedAt, osLocationOn)
            }.collect { (requestedAt, osLocationOn) ->
                if (requestedAt != null && !osLocationOn) {
                    _pendingLocationEnablePrompt.value = requestedAt
                    postLocationRequestNotification()
                } else {
                    _pendingLocationEnablePrompt.value = null
                    cancelLocationRequestNotification()
                    if (requestedAt != null && osLocationOn) {
                        locationRepository.acknowledgeLocationEnableRequest(deviceId)
                        locationRepository.syncDeviceStatus(deviceId)
                        geoFallbackEngine.requestImmediateRefresh()
                    }
                }
            }
        }
        return START_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        watchdogScheduler.triggerImmediateCheck()
    }

    override fun onDestroy() {
        _isRunning.value = false
        _isEnforcementMode.value = false
        _pendingLocationEnablePrompt.value = null
        geoFallbackEngine.stop()
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun stopSelfCleanly() {
        serviceScope.launch {
            preferencesRepository.setTrackingEnabled(false)
            watchdogScheduler.cancelWatchdog()
        }
        geoFallbackEngine.stop()
        _isRunning.value = false
        _isEnforcementMode.value = false
        _pendingLocationEnablePrompt.value = null
        cancelLocationRequestNotification()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun observeOsLocationState() = callbackFlow {
        trySend(PermissionHelper.isOsLocationEnabled(this@LocationTrackerService))
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                trySend(PermissionHelper.isOsLocationEnabled(this@LocationTrackerService))
            }
        }
        val filter = IntentFilter(LocationManager.PROVIDERS_CHANGED_ACTION).apply {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                addAction(LocationManager.MODE_CHANGED_ACTION)
            }
        }
        ContextCompat.registerReceiver(
            this@LocationTrackerService,
            receiver,
            filter,
            ContextCompat.RECEIVER_EXPORTED
        )
        awaitClose { unregisterReceiver(receiver) }
    }.distinctUntilChanged()

    private fun postLocationRequestNotification() {
        val promptIntent = Intent(this, ChildSetupActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra(ChildSetupActivity.EXTRA_PROMPT_LOCATION_ENABLE, true)
        }
        val pendingIntent = PendingIntent.getActivity(
            this,
            101,
            promptIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = NotificationCompat.Builder(this, ALERT_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_safepath_status)
            .setContentTitle(getString(R.string.notification_location_request_title))
            .setContentText(getString(R.string.notification_location_request_body))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setAutoCancel(true)
            .setContentIntent(pendingIntent)
            .build()

        getSystemService(NotificationManager::class.java)?.notify(NOTIFICATION_ALERT_ID, notification)
    }

    private fun cancelLocationRequestNotification() {
        getSystemService(NotificationManager::class.java)?.cancel(NOTIFICATION_ALERT_ID)
    }

    private fun buildNotification(enforced: Boolean): Notification {
        val pendingIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, ChildSetupActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val body = if (enforced) {
            "GPS off — Enforced Wi-Fi & Cell triangulation active."
        } else {
            getString(R.string.notification_active_body)
        }
        return NotificationCompat.Builder(this, NOTIFICATION_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_safepath_status)
            .setContentTitle(getString(R.string.notification_active_title))
            .setContentText(body)
            .setOngoing(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setContentIntent(pendingIntent)
            .build()
    }

    companion object {
        const val NOTIFICATION_CHANNEL_ID = "safepath_active_channel"
        const val ALERT_CHANNEL_ID = "safepath_alert_channel"
        private const val NOTIFICATION_ID = 4001
        private const val NOTIFICATION_ALERT_ID = 4002
        private const val ACTION_START = "com.safepath.app.action.START_TRACKING"
        private const val ACTION_STOP = "com.safepath.app.action.STOP_TRACKING"

        private val _isRunning = MutableStateFlow(false)
        val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()

        private val _isEnforcementMode = MutableStateFlow(false)
        val isEnforcementMode: StateFlow<Boolean> = _isEnforcementMode.asStateFlow()

        private val _pendingLocationEnablePrompt = MutableStateFlow<Long?>(null)
        val pendingLocationEnablePrompt: StateFlow<Long?> = _pendingLocationEnablePrompt.asStateFlow()

        fun start(context: Context) {
            ContextCompat.startForegroundService(
                context,
                Intent(context, LocationTrackerService::class.java).apply { action = ACTION_START }
            )
        }

        fun stop(context: Context) {
            context.startService(
                Intent(context, LocationTrackerService::class.java).apply { action = ACTION_STOP }
            )
        }
    }
}
