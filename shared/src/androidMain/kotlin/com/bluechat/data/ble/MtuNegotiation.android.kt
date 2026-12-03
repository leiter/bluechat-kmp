package com.bluechat.data.ble

import com.juul.kable.AndroidPeripheral
import com.juul.kable.Peripheral

internal actual suspend fun Peripheral.requestLargeMtu(): Int? {
    val android = this as? AndroidPeripheral ?: return null
    // A peer may refuse or negotiate downwards; what it agreed is the return value, taken
    // from the callback's own event. Failing here is not fatal -- the caller falls back to
    // `maximumWriteValueLengthForType`, and to the 23-byte default under that.
    return runCatching { android.requestMtu(DESIRED_MTU) }.getOrNull()
}
