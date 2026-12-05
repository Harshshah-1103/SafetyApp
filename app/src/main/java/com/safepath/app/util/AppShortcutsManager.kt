package com.safepath.app.util

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import com.safepath.app.presentation.setup.ChildSetupActivity
import com.safepath.app.R
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Toggles home-screen icon visibility for Privacy Mode via `<activity-alias>` and
 * updates dynamic launcher shortcuts via [ShortcutManagerCompat], while leaving
 * [com.safepath.app.service.LocationTrackerService] running (`DONT_KILL_APP`).
 */
@Singleton
class AppShortcutsManager @Inject constructor(
    @ApplicationContext private val context: Context
) {
    private val launcherAlias = ComponentName(
        context.packageName,
        "${context.packageName}.MainActivityLauncherAlias"
    )

    fun setPrivacyMode(enabled: Boolean) {
        val state = if (enabled) {
            PackageManager.COMPONENT_ENABLED_STATE_DISABLED
        } else {
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED
        }
        context.packageManager.setComponentEnabledSetting(
            launcherAlias,
            state,
            PackageManager.DONT_KILL_APP
        )
        if (enabled) {
            ShortcutManagerCompat.removeAllDynamicShortcuts(context)
        } else {
            val shortcut = ShortcutInfoCompat.Builder(context, "safepath_dashboard")
                .setShortLabel(context.getString(R.string.shortcut_dashboard_short))
                .setLongLabel(context.getString(R.string.shortcut_dashboard_long))
                .setIcon(IconCompat.createWithResource(context, R.drawable.ic_safepath_status))
                .setIntent(Intent(context, ChildSetupActivity::class.java).setAction(Intent.ACTION_VIEW))
                .build()
            ShortcutManagerCompat.setDynamicShortcuts(context, listOf(shortcut))
        }
    }

    fun isLauncherIconHidden(): Boolean =
        context.packageManager.getComponentEnabledSetting(launcherAlias) ==
            PackageManager.COMPONENT_ENABLED_STATE_DISABLED
}
