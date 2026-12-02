package com.bluechat.demo

import platform.Foundation.NSUserDefaults
import kotlin.experimental.ExperimentalNativeApi

/**
 * Stored in `NSUserDefaults` with the other preferences. Available only in a debug binary,
 * which is what Xcode's Debug configuration builds.
 *
 * It can also be switched on from the command line, without touching the UI:
 * `xcrun simctl launch booted com.bluechat.ios -demo_mode YES` (launch arguments land in
 * `NSUserDefaults`' argument domain for that run).
 */
@OptIn(ExperimentalNativeApi::class)
class IosDemoModeSettings : DemoModeSettings {

    private val defaults = NSUserDefaults.standardUserDefaults

    override val isAvailable: Boolean = Platform.isDebugBinary

    override val isEnabled: Boolean get() = defaults.boolForKey(KEY)

    override fun setEnabled(enabled: Boolean) {
        defaults.setBool(enabled, forKey = KEY)
    }

    override val isActive: Boolean = isAvailable && isEnabled

    private companion object {
        const val KEY = "demo_mode"
    }
}
