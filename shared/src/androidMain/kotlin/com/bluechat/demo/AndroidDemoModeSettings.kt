package com.bluechat.demo

import android.content.Context
import android.content.pm.ApplicationInfo

/**
 * Stored next to the other preferences in `bluechat_prefs`. Available only when the app is
 * debuggable, i.e. a debug build.
 */
class AndroidDemoModeSettings(context: Context) : DemoModeSettings {

    private val prefs = context.getSharedPreferences("bluechat_prefs", Context.MODE_PRIVATE)

    override val isAvailable: Boolean =
        (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0

    override val isEnabled: Boolean get() = prefs.getBoolean(KEY, false)

    override fun setEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY, enabled).apply()
    }

    override val isActive: Boolean = isAvailable && isEnabled

    private companion object {
        const val KEY = "demo_mode"
    }
}
