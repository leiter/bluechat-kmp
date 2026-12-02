package com.bluechat.data.ble

import android.util.Log

internal actual fun bleLog(area: String, message: String) {
    // android.util.Log is a stub in JVM unit tests; logging must never fail a test.
    runCatching { Log.i("Bluechat/$area", message) }
}
