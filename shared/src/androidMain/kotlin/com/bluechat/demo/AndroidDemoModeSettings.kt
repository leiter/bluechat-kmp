package com.bluechat.demo

import android.content.Context
import com.bluechat.util.isDebugBuild

/** Stored next to the other preferences in `bluechat_prefs`. Available only in a debug build. */
class AndroidDemoModeSettings(context: Context) : DemoModeSettings {

    private val prefs = context.getSharedPreferences("bluechat_prefs", Context.MODE_PRIVATE)

    override val isAvailable: Boolean = isDebugBuild

    override val isEnabled: Boolean get() = prefs.getBoolean(KEY, false)

    override fun setEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY, enabled).apply()
    }

    override val isActive: Boolean = isAvailable && isEnabled

    private companion object {
        const val KEY = "demo_mode"
    }
}
