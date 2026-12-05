package com.safepath.app

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import com.safepath.app.presentation.permission.PermissionActivity
import com.safepath.app.presentation.setup.ChildSetupActivity
import com.safepath.app.util.PermissionHelper
import dagger.hilt.android.AndroidEntryPoint

/**
 * Legacy entry router delegating to [PermissionActivity] until "Always Allow" is granted,
 * then opening [ChildSetupActivity].
 */
@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val destination = if (PermissionHelper.hasAllRequiredLocationPermissions(this)) {
            ChildSetupActivity::class.java
        } else {
            PermissionActivity::class.java
        }
        startActivity(
            Intent(this, destination).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
            }
        )
        finish()
    }
}
