package com.bluechat.data.ble

import com.bluechat.domain.model.RadioState
import com.bluechat.domain.repository.BluetoothRadio
import kotlinx.coroutines.flow.MutableStateFlow

/** A radio that is whatever it is set to: always on in demo mode, switchable in tests. */
class FixedBluetoothRadio(initial: RadioState = RadioState.On) : BluetoothRadio {
    override val state = MutableStateFlow(initial)
}
