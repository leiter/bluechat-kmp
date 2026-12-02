package com.bluechat.demo

import com.bluechat.util.isDebugBuild
import platform.Foundation.NSUserDefaults

/**
 * Stored in `NSUserDefaults` with the other preferences. Available only in a debug binary,
 * which is what Xcode's Debug configuration builds.
 *
 * It can also be switched on from the command line, without touching the UI:
 * `xcrun simctl launch booted com.bluechat.ios -demo_mode YES` (launch arguments land in
 * `NSUserDefaults`' argument domain for that run).
 */
class IosDemoModeSettings : DemoModeSettings {

    private val defaults = NSUserDefaults.standardUserDefaults

    override val isAvailable: Boolean = isDebugBuild

    override val isEnabled: Boolean get() = defaults.boolForKey(KEY)

    override fun setEnabled(enabled: Boolean) {
        defaults.setBool(enabled, forKey = KEY)
    }

    override val isActive: Boolean = isAvailable && isEnabled

    private companion object {
        const val KEY = "demo_mode"
    }
}
