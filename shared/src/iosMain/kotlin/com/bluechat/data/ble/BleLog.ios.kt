package com.bluechat.data.ble

import platform.Foundation.NSLog

internal actual fun bleLog(area: String, message: String) {
    NSLog("Bluechat/%@: %@", area, message)
}
