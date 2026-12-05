package com.safepath.app.presentation.permission

import android.Manifest
import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.LocationOn
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.SignalCellularAlt
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityCompat
import com.safepath.app.presentation.setup.ChildSetupActivity
import com.safepath.app.presentation.theme.SafePathTheme
import com.safepath.app.util.PermissionHelper
import dagger.hilt.android.AndroidEntryPoint

/**
 * First-launch "Always Allow" Permission Gate.
 *
 * **Why this gate is required:**
 * On Android 10+ (API 29+), granting only "While Using the App" causes the OS to revoke
 * background access to `WifiManager.scanResults` and `TelephonyManager.allCellInfo` once the
 * screen locks or the user switches apps. If GPS is also toggled off in System Settings, the
 * Geo-Fallback Engine would lose Wi-Fi BSSID and Cell Tower telemetry and drift 25km+ onto a
 * coarse ISP/IP centroid. This Activity blocks entry to [ChildSetupActivity] until
 * `ACCESS_BACKGROUND_LOCATION` ("Allow all the time") is verified.
 */
@AndroidEntryPoint
class PermissionActivity : ComponentActivity() {

    private var permissionCheckTick by mutableIntStateOf(0)
    private var hasAttemptedForegroundRequest by mutableStateOf(false)
    private var hasAttemptedBackgroundRequest by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (PermissionHelper.hasAllRequiredLocationPermissions(this)) {
            navigateToChildSetup()
            return
        }

        enableEdgeToEdge()
        setContent {
            SafePathTheme {
                Surface(modifier = Modifier.fillMaxSize()) {
                    // Re-reads permission flags whenever permissionCheckTick increments onResume or callback
                    val tick = permissionCheckTick
                    val hasForeground = tick >= 0 && PermissionHelper.hasForegroundLocationPermission(this)
                    val hasBackground = tick >= 0 && PermissionHelper.hasBackgroundLocationPermission(this)
                    val showFgRationale = ActivityCompat.shouldShowRequestPermissionRationale(
                        this,
                        Manifest.permission.ACCESS_FINE_LOCATION
                    )
                    val showBgRationale = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
                        ActivityCompat.shouldShowRequestPermissionRationale(
                            this,
                            Manifest.permission.ACCESS_BACKGROUND_LOCATION
                        )
                    val bgOptionLabel = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        runCatching { packageManager.backgroundPermissionOptionLabel.toString() }
                            .getOrDefault("Allow all the time")
                    } else {
                        "Allow all the time"
                    }

                    val fgLauncher = rememberLauncherForActivityResult(
                        ActivityResultContracts.RequestMultiplePermissions()
                    ) {
                        hasAttemptedForegroundRequest = true
                        onPermissionsUpdated()
                    }

                    val bgLauncher = rememberLauncherForActivityResult(
                        ActivityResultContracts.RequestPermission()
                    ) {
                        hasAttemptedBackgroundRequest = true
                        onPermissionsUpdated()
                    }

                    PermissionGateScreen(
                        hasForeground = hasForeground,
                        hasBackground = hasBackground,
                        showFgRationale = showFgRationale,
                        showBgRationale = showBgRationale,
                        hasAttemptedFg = hasAttemptedForegroundRequest,
                        hasAttemptedBg = hasAttemptedBackgroundRequest,
                        backgroundOptionLabel = bgOptionLabel,
                        onRequestForeground = {
                            fgLauncher.launch(
                                arrayOf(
                                    Manifest.permission.ACCESS_FINE_LOCATION,
                                    Manifest.permission.ACCESS_COARSE_LOCATION
                                )
                            )
                        },
                        onRequestBackground = {
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                                val shouldLaunchPrompt =
                                    !hasAttemptedBackgroundRequest ||
                                        ActivityCompat.shouldShowRequestPermissionRationale(
                                            this,
                                            Manifest.permission.ACCESS_BACKGROUND_LOCATION
                                        )
                                if (shouldLaunchPrompt) {
                                    bgLauncher.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
                                } else {
                                    startActivity(PermissionHelper.buildAppSettingsIntent(this))
                                }
                            }
                        },
                        onOpenAppSettings = {
                            startActivity(PermissionHelper.buildAppSettingsIntent(this))
                        }
                    )
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        onPermissionsUpdated()
    }

    private fun onPermissionsUpdated() {
        permissionCheckTick += 1
        if (PermissionHelper.hasAllRequiredLocationPermissions(this)) {
            navigateToChildSetup()
        }
    }

    private fun navigateToChildSetup() {
        startActivity(
            Intent(this, ChildSetupActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
            }
        )
        finish()
    }
}

@Composable
private fun PermissionGateScreen(
    hasForeground: Boolean,
    hasBackground: Boolean,
    showFgRationale: Boolean,
    showBgRationale: Boolean,
    hasAttemptedFg: Boolean,
    hasAttemptedBg: Boolean,
    backgroundOptionLabel: String,
    onRequestForeground: () -> Unit,
    onRequestBackground: () -> Unit,
    onOpenAppSettings: () -> Unit
) {
    Scaffold { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Spacer(Modifier.height(8.dp))

            if (!hasForeground) {
                // Step 1: Request ACCESS_FINE_LOCATION + ACCESS_COARSE_LOCATION
                Icon(
                    imageVector = Icons.Rounded.LocationOn,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(44.dp)
                )
                Text(
                    text = "Step 1 of 2: Enable Precise Location",
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "StealthTracker requires Precise Location (Fine + Coarse) to read GPS satellites, nearby Wi-Fi BSSIDs, and Cell Tower IDs.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                PermissionReasonCard(
                    icon = Icons.Rounded.Wifi,
                    title = "Wi-Fi BSSID Positioning (<100m)",
                    body = "Scans top nearby Wi-Fi routers when GPS is switched off indoors."
                )
                PermissionReasonCard(
                    icon = Icons.Rounded.SignalCellularAlt,
                    title = "Cell Tower Triangulation (~300m)",
                    body = "Reads LTE, GSM, WCDMA, and 5G NR towers as a resilient network backup."
                )

                val permanentlyDeniedFg = hasAttemptedFg && !showFgRationale
                if (permanentlyDeniedFg) {
                    Card(
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.errorContainer
                        ),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = "Location permission was denied. Open System Settings -> Permissions -> Location and select \"$backgroundOptionLabel\".",
                            modifier = Modifier.padding(14.dp),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer
                        )
                    }
                    Button(
                        onClick = onOpenAppSettings,
                        modifier = Modifier.fillMaxWidth().height(52.dp)
                    ) {
                        Icon(Icons.Rounded.Settings, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text("Open App Location Settings")
                    }
                } else {
                    Button(
                        onClick = onRequestForeground,
                        modifier = Modifier.fillMaxWidth().height(52.dp)
                    ) {
                        Text("Grant Precise Location")
                    }
                }
            } else if (!hasBackground) {
                // Step 2 & 3 (Critical): "While Using the App" is NOT enough — block and explain
                Icon(
                    imageVector = Icons.Rounded.Warning,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.error,
                    modifier = Modifier.size(44.dp)
                )
                Text(
                    text = "Why 'Always Allow' is Required for Precision",
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold
                )
                Card(
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.65f)
                    ),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = "Currently set to \"While Using the App\". StealthTracker cannot proceed until \"$backgroundOptionLabel\" is enabled. Without background access, Android blocks Wi-Fi BSSID scans and Cell Tower reads when GPS is toggled off, causing 25km+ location drift.",
                        modifier = Modifier.padding(14.dp),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onErrorContainer
                    )
                }

                PermissionReasonCard(
                    icon = Icons.Rounded.Security,
                    title = "Works Even When GPS Switch Is Off",
                    body = "Background location keeps Wi-Fi BSSID + Cell Tower triangulation active while the screen is locked."
                )
                PermissionReasonCard(
                    icon = Icons.Rounded.Settings,
                    title = "How to Confirm",
                    body = "Tap below and choose \"$backgroundOptionLabel\" on the system Location permission screen."
                )

                val mustUseSettings = hasAttemptedBg && !showBgRationale
                if (mustUseSettings) {
                    Button(
                        onClick = onOpenAppSettings,
                        modifier = Modifier.fillMaxWidth().height(52.dp)
                    ) {
                        Icon(Icons.Rounded.Settings, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text("Open Settings & Select '$backgroundOptionLabel'")
                    }
                } else {
                    Button(
                        onClick = onRequestBackground,
                        modifier = Modifier.fillMaxWidth().height(52.dp)
                    ) {
                        Text("Enable '$backgroundOptionLabel'")
                    }
                    OutlinedButton(
                        onClick = onOpenAppSettings,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Open System App Settings")
                    }
                }
            }
        }
    }
}

@Composable
private fun PermissionReasonCard(
    icon: ImageVector,
    title: String,
    body: String
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.padding(14.dp),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary
            )
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                Text(body, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}
