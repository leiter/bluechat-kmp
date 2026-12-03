package com.bluechat.data.ble

import com.juul.kable.Peripheral

/**
 * CoreBluetooth negotiates the MTU itself, so there is nothing to request and nothing it
 * reports back here: the agreed size is read from `maximumWriteValueLengthForType`.
 */
internal actual suspend fun Peripheral.requestLargeMtu(): Int? = null
