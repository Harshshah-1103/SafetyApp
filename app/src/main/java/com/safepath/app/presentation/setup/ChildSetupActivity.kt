package com.safepath.app.presentation.setup

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import com.safepath.app.presentation.navigation.SafePathNavGraph
import com.safepath.app.presentation.permission.PermissionActivity
import com.safepath.app.presentation.theme.SafePathTheme
import com.safepath.app.util.PermissionHelper
import dagger.hilt.android.AndroidEntryPoint

/**
 * Primary onboarding & parent-monitoring host Activity.
 * Strictly gated behind [PermissionActivity]: if "Always Allow" (`ACCESS_BACKGROUND_LOCATION`)
 * is missing or later revoked in System Settings, the user is redirected back to the gate.
 */
@AndroidEntryPoint
class ChildSetupActivity : ComponentActivity() {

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
    }

    override fun onResume() {
        super.onResume()
        if (!PermissionHelper.hasAllRequiredLocationPermissions(this)) {
            redirectToPermissionGate()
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
}
