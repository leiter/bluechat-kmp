package com.bluechat.data.ble

import platform.Foundation.NSLog

internal actual fun bleLog(area: String, message: String) {
    // One preformatted string, '%' escaped: a Kotlin String passed through NSLog's C varargs
    // as "%@" is not bridged to an NSString and crashed the process (SIGSEGV).
    NSLog("Bluechat/$area: $message".replace("%", "%%"))
}
