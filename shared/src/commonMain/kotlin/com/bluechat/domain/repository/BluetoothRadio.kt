package com.bluechat.domain.repository

import com.bluechat.domain.model.RadioState
import kotlinx.coroutines.flow.StateFlow

/**
 * The adapter's state, observed in one place for the whole app (the Bluetooth error pass).
 *
 * Before, the radio going off and on reached the chat list banner, the picker, the server, the
 * client's reconnect and the session service through five separate guesses (a failed scan, a
 * broadcast receiver, a CoreBluetooth callback, failed reconnect attempts, latched messages),
 * and nothing retired their messages when it came back (defects #20, #21). Read this instead:
 * a message derived from it goes away by itself when the radio is back.
 *
 * A process-wide singleton: Android's `AndroidBluetoothRadio` (`ACTION_STATE_CHANGED`), iOS's
 * `IosBluetoothRadio` (a state-only `CBCentralManager`), and [com.bluechat.data.ble.FixedBluetoothRadio]
 * for demo mode and tests.
 */
interface BluetoothRadio {
    val state: StateFlow<RadioState>
}
