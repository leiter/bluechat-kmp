package com.bluechat.data.ble

/**
 * Connection lifecycle events, for reading back after a two-phone test: Logcat tag
 * `Bluechat/<area>` on Android, the device console on iOS. Never message contents.
 */
internal expect fun bleLog(area: String, message: String)
