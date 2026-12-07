package com.safepath.app.presentation.setup

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.safepath.app.data.location.GeoFallbackEngine
import com.safepath.app.domain.repository.DevicePreferencesRepository
import com.safepath.app.domain.repository.LocationRepository
import com.safepath.app.presentation.navigation.SafePathNavGraph
import com.safepath.app.presentation.permission.PermissionActivity
import com.safepath.app.presentation.theme.SafePathTheme
import com.safepath.app.service.LocationTrackerService
import com.safepath.app.util.PermissionHelper
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Primary onboarding & parent-monitoring host Activity.
 * Strictly gated behind [PermissionActivity]: if "Always Allow" (`ACCESS_BACKGROUND_LOCATION`)
 * is missing or later revoked in System Settings, the user is redirected back to the gate.
 */
@AndroidEntryPoint
class ChildSetupActivity : ComponentActivity() {

    @Inject lateinit var locationRepository: LocationRepository
    @Inject lateinit var preferencesRepository: DevicePreferencesRepository
    @Inject lateinit var geoFallbackEngine: GeoFallbackEngine

    private var lastPromptedRequestAt: Long = -1L

    private val enableLocationLauncher = registerForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult()
    ) {
        handleLocationStateAfterPrompt()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!PermissionHelper.hasAllRequiredLocationPermissions(this)) {
            redirectToPermissionGate()
            return
        }
        enableEdgeToEdge()
        setContent {
            SafePathTheme {
                Surface(modifier = Modifier.fillMaxSize()) {
                    SafePathNavGraph()
                }
            }
        }

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                LocationTrackerService.pendingLocationEnablePrompt.collect { requestedAt ->
                    if (requestedAt != null &&
                        requestedAt != lastPromptedRequestAt &&
                        !PermissionHelper.isOsLocationEnabled(this@ChildSetupActivity)
                    ) {
                        lastPromptedRequestAt = requestedAt
                        promptTurnOnLocation()
                    }
                }
            }
        }

        if (intent?.getBooleanExtra(EXTRA_PROMPT_LOCATION_ENABLE, false) == true) {
            promptTurnOnLocation()
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.getBooleanExtra(EXTRA_PROMPT_LOCATION_ENABLE, false)) {
            promptTurnOnLocation()
        }
    }

    override fun onResume() {
        super.onResume()
        if (!PermissionHelper.hasAllRequiredLocationPermissions(this)) {
            redirectToPermissionGate()
            return
        }
        handleLocationStateAfterPrompt()
    }

    fun promptTurnOnLocation() {
        PermissionHelper.launchEnableLocationDialog(
            activity = this,
            launcher = enableLocationLauncher,
            onAlreadyEnabled = { handleLocationStateAfterPrompt() }
        )
    }

    private fun handleLocationStateAfterPrompt() {
        if (PermissionHelper.isOsLocationEnabled(this)) {
            lifecycleScope.launch {
                val deviceId = preferencesRepository.getOrGenerateDeviceId()
                locationRepository.acknowledgeLocationEnableRequest(deviceId)
                locationRepository.syncDeviceStatus(deviceId)
                geoFallbackEngine.requestImmediateRefresh()
            }
        }
    }

    private fun redirectToPermissionGate() {
        startActivity(
            Intent(this, PermissionActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
            }
        )
        finish()
    }

    companion object {
        const val EXTRA_PROMPT_LOCATION_ENABLE = "extra_prompt_location_enable"
    }
}
