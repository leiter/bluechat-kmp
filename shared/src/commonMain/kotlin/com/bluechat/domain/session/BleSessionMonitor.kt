package com.bluechat.domain.session

import com.bluechat.domain.model.ConnectionState
import com.bluechat.domain.repository.BleController
import com.bluechat.domain.repository.BluetoothRadio
import com.bluechat.domain.repository.BlePeripheralServer
import com.bluechat.domain.repository.PeerDirectory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

/**
 * A single answer to "is this app currently holding a Bluetooth session open?", folded from
 * both BLE roles.
 *
 * This exists so the platform lifecycle layer has one thing to watch. On Android a foreground
 * service is started while [BleSession.isActive] is true and stopped when it goes false; the
 * same flow supplies the text for that service's ongoing notification. iOS has no equivalent
 * requirement, so nothing consumes it there yet.
 *
 * It is deliberately a passive observer: it never starts or stops either role, it only reports.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class BleSessionMonitor(
    server: BlePeripheralServer,
    bleController: BleController,
    peerDirectory: PeerDirectory,
    radio: BluetoothRadio,
) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    val session: StateFlow<BleSession> = combine(
        server.serverState,
        server.connectedClients,
        bleController.connectionState,
        bleController.connectedDeviceId,
        radio.state,
    ) { serverState, clients, connectionState, transportId, radioState ->
        BleSession(
            // Waiting for Bluetooth counts: the server comes back by itself when the radio
            // does, which it can only if the process is still there.
            isServerActive = serverState.isWanted,
            connectedClientCount = clients.size,
            isClientConnected = connectionState == ConnectionState.Connected,
            isClientReconnecting = connectionState == ConnectionState.Reconnecting,
            clientTransportId = transportId,
            isWaitingForBluetooth = radioState.isProblem,
        )
    }.flatMapLatest { snapshot ->
        // Resolve the peer's announced name so the notification can say who we are talking to
        // rather than quoting a MAC address at the user.
        val transportId = snapshot.clientTransportId
        if (transportId == null || !(snapshot.isClientConnected || snapshot.isClientReconnecting)) {
            flowOf(snapshot)
        } else {
            peerDirectory.observeDisplayName(transportId)
                .map { name -> snapshot.copy(clientPeerName = name) }
        }
    }.stateIn(scope, SharingStarted.Eagerly, BleSession())
}

/** Immutable snapshot of what the radio is doing, in whichever role(s) are live. */
data class BleSession(
    val isServerActive: Boolean = false,
    val connectedClientCount: Int = 0,
    val isClientConnected: Boolean = false,
    /** The link dropped and the client is getting it back, possibly waiting for Bluetooth. */
    val isClientReconnecting: Boolean = false,
    val clientTransportId: String? = null,
    val clientPeerName: String? = null,
    /** Bluetooth is off or not allowed: whatever is active is waiting for it. */
    val isWaitingForBluetooth: Boolean = false,
) {
    /**
     * True while messaging can happen, or will again by itself: a server waiting for Bluetooth
     * and a client reconnecting count. This is what gates the Android foreground service:
     * without it, the process that would bring them back could be gone when the radio is back.
     */
    val isActive: Boolean get() = isServerActive || isClientConnected || isClientReconnecting
}
