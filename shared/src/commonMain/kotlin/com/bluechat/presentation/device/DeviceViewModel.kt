package com.bluechat.presentation.device

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.bluechat.domain.model.ConnectionState
import com.bluechat.domain.repository.BleController
import com.bluechat.domain.repository.BluetoothRadio
import com.bluechat.domain.repository.ContactRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

class DeviceViewModel(
    private val bleController: BleController,
    private val contactRepository: ContactRepository,
    radio: BluetoothRadio,
) : ViewModel() {

    private val _state = MutableStateFlow(DeviceUiState())

    /** The radio's problem, if any, else the client's error. */
    private val error = combine(radio.state, bleController.lastError) { radioState, error ->
        radioState.problem ?: error
    }

    init {
        // The sticky copy below outlived its cause (#21's family): whatever the picker last
        // complained about is superseded once the radio is the problem, and must not come back
        // when the radio does.
        viewModelScope.launch {
            radio.state.collect { if (it.isProblem) _state.update { s -> s.copy(errorMessage = null) } }
        }
    }

    val state = combine(
        _state,
        bleController.scannedDevices,
        bleController.connectionState,
        error,
        contactRepository.observeAll(),
    ) { state, devices, connState, error, contacts ->
        state.copy(
            scannedDevices = devices,
            isConnecting = connState == ConnectionState.Connecting,
            isConnected = connState == ConnectionState.Connected,
            favouriteContacts = contacts.filter { it.isFavourite },
            // Built from the whole contact list rather than queried per row, so the list does
            // not fire one database read per scan result per recomposition.
            knownByTransportId = contacts.associateBy { it.lastTransportId },
            // A scan that dies (missing permission, Bluetooth off, location off) otherwise
            // looks exactly like "no devices nearby", so the last one is kept -- but not past
            // a connection: a live link means whatever we last complained about is over, and
            // a stale "Device is no longer in range" sat here while the chat behind it was
            // connected.
            errorMessage = if (connState == ConnectionState.Connected) null else error ?: state.errorMessage,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), DeviceUiState())

    fun startScan() {
        _state.update { it.copy(isScanning = true, errorMessage = null) }
        bleController.clearError()
        bleController.startScan()
    }

    fun stopScan() {
        bleController.stopScan()
        _state.update { it.copy(isScanning = false) }
    }

    fun connectToDevice(deviceId: String) {
        _state.update { it.copy(connectedDeviceId = deviceId, errorMessage = null) }
        bleController.clearError()
        viewModelScope.launch {
            try {
                bleController.connect(deviceId)
            } catch (e: Exception) {
                _state.update { it.copy(errorMessage = it.errorMessage ?: e.message) }
            }
        }
    }

    fun disconnectFromDevice() {
        viewModelScope.launch {
            bleController.disconnect()
            _state.update { it.copy(connectedDeviceId = null) }
        }
    }

    /**
     * Takes a *contact* id, not a device address.
     *
     * Phase 9's version took whatever identifier the scan row carried, which is why favourites
     * did not survive address randomisation. The screen only offers a star on rows it could
     * resolve to a contact, so there is no caller without one.
     */
    fun toggleFavourite(contactId: String) {
        viewModelScope.launch {
            contactRepository.toggleFavourite(contactId)
        }
    }

    // NOTE: deliberately no onCleared()/release() here. BleController is an application-scoped
    // singleton; releasing it when this screen's ViewModel is cleared cancelled its coroutine
    // scope for good, leaving scanning and messaging dead for the rest of the process.
}
