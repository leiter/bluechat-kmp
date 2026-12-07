package com.bluechat.data.ble

import com.bluechat.domain.model.RadioState
import com.bluechat.domain.repository.BluetoothRadio
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import platform.CoreBluetooth.CBCentralManager
import platform.CoreBluetooth.CBCentralManagerDelegateProtocol
import platform.CoreBluetooth.CBCentralManagerOptionShowPowerAlertKey
import platform.CoreBluetooth.CBManagerState
import platform.CoreBluetooth.CBManagerStatePoweredOff
import platform.CoreBluetooth.CBManagerStatePoweredOn
import platform.CoreBluetooth.CBManagerStateUnauthorized
import platform.CoreBluetooth.CBManagerStateUnsupported
import platform.darwin.NSObject

/**
 * The radio's state from a `CBCentralManager` that does nothing else: no scans, no
 * connections, no restore identifier. CoreBluetooth reports every state change to every
 * manager, so this sees what kable's and the server's managers see, including "not allowed".
 *
 * The system's own "Turn on Bluetooth" alert is off for this manager: the app says it itself,
 * in the banner, and two managers would otherwise both raise the alert.
 */
class IosBluetoothRadio : BluetoothRadio {

    private val _state = MutableStateFlow(RadioState.Unknown)
    override val state: StateFlow<RadioState> = _state.asStateFlow()

    private val delegate = object : NSObject(), CBCentralManagerDelegateProtocol {
        override fun centralManagerDidUpdateState(central: CBCentralManager) {
            _state.value = central.state.toRadioState()
        }
    }

    // Held for the life of the process; the delegate is called on the main queue.
    private val manager = CBCentralManager(
        delegate = delegate,
        queue = null,
        options = mapOf<Any?, Any?>(CBCentralManagerOptionShowPowerAlertKey to false),
    )

    private fun CBManagerState.toRadioState(): RadioState = when (this) {
        CBManagerStatePoweredOn -> RadioState.On
        CBManagerStatePoweredOff -> RadioState.Off
        CBManagerStateUnauthorized -> RadioState.Unauthorized
        CBManagerStateUnsupported -> RadioState.Unsupported
        else -> RadioState.Unknown // Unknown, Resetting: passing
    }
}
