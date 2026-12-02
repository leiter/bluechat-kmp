package com.bluechat.testing

import com.bluechat.data.ble.InboundConnection
import com.bluechat.data.ble.inboundMessages
import com.bluechat.data.protocol.Envelope
import com.bluechat.data.protocol.ProtocolCodec
import com.bluechat.data.protocol.toPeerMessage
import com.bluechat.domain.model.BleDevice
import com.bluechat.domain.model.ConnectedClient
import com.bluechat.domain.model.ConnectionState
import com.bluechat.domain.model.PeerMessage
import com.bluechat.domain.model.ServerState
import com.bluechat.domain.repository.AppPreferences
import com.bluechat.domain.repository.BleController
import com.bluechat.domain.repository.BlePeripheralServer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onSubscription
import kotlinx.coroutines.launch
import kotlin.time.Clock

/*
 * An in-memory Bluetooth link, for end-to-end tests that run two or more complete app stacks
 * against each other without a radio.
 *
 * What is real: everything above the transport (coordinator, repositories, ViewModels), the
 * wire format (ProtocolCodec: JSON envelopes split into frames and reassembled), and the
 * client's frame-to-message path, which goes through the same `inboundMessages` helper as
 * KableCentralController.
 *
 * What is simulated, and so NOT covered by these tests:
 *  - the radio and the OS Bluetooth stacks (kable, CoreBluetooth, Android's GATT server);
 *  - scanning, MTU negotiation (one fixed frame size for the whole air), RSSI;
 *  - KableCentralController's auto-reconnect: a lost link here simply goes Disconnected;
 *  - timing: frames are delivered in order and never lost, [SimulatedAir.frameIntervalMillis]
 *    of virtual time apart. That spacing matters: it is what lets several collectors interleave
 *    frame by frame, as they do on a real radio.
 *
 * Behaviour copied from the real adapters, because the app depends on it:
 *  - the server announces its profile only once the client has subscribed to notifications
 *    (the CCCD write), which is when a real notification can first reach the client;
 *  - the client announces its profile right after connecting (KableCentralController.onConnected);
 *  - `send` (client) and `sendTo` (server) throw when the peer is not connected, while
 *    receipts and typing silently do nothing.
 */

/** The shared medium. Servers become reachable by advertising on it. */
class SimulatedAir(
    /** Bytes per frame, header included. 20 is the worst case: the default ATT MTU of 23. */
    val frameSize: Int = 20,
    /** Virtual time between two frames on the air. */
    val frameIntervalMillis: Long = 1,
) {
    internal val advertising = mutableMapOf<String, SimulatedPeripheralServer>()

    /** Total frames that crossed the air, in either direction. */
    var framesCarried: Int = 0
        internal set
}

class SimulatedPeripheralServer(
    private val air: SimulatedAir,
    val address: String,
    private val prefs: AppPreferences,
) : BlePeripheralServer {

    private val _serverState = MutableStateFlow(ServerState.Idle)
    override val serverState: StateFlow<ServerState> = _serverState.asStateFlow()

    private val _connectedClients = MutableStateFlow<List<ConnectedClient>>(emptyList())
    override val connectedClients: StateFlow<List<ConnectedClient>> = _connectedClients.asStateFlow()

    // Same shape as the real servers: hot, with a buffer, emitted with tryEmit.
    private val _incomingMessages = MutableSharedFlow<PeerMessage>(extraBufferCapacity = 64)
    override val incomingMessages: Flow<PeerMessage> = _incomingMessages.asSharedFlow()

    private val _lastError = MutableStateFlow<String?>(null)
    override val lastError: StateFlow<String?> = _lastError.asStateFlow()

    private var nextMessageId = 0
    private val codec = ProtocolCodec(nextMessageId = { nextMessageId++ })
    private val clients = linkedMapOf<String, SimulatedCentral>()

    override fun startAdvertising() {
        air.advertising[address] = this
        _serverState.value = ServerState.Advertising
    }

    override fun stopAdvertising() {
        air.advertising.remove(address)
        clients.values.toList().forEach { it.onLinkLost() }
        clients.keys.forEach(codec::forget)
        clients.clear()
        publishClients()
        _serverState.value = ServerState.Idle
    }

    internal fun accept(central: SimulatedCentral) {
        clients[central.address] = central
        publishClients()
    }

    /** The client enabled notifications: announce who we are, as the real servers do. */
    internal suspend fun onSubscribed(central: SimulatedCentral) {
        if (central.address !in clients) return
        sendEnvelope(
            central,
            Envelope.Profile(senderId = prefs.localPeerId, displayName = prefs.displayName.first()),
        )
    }

    /** One write from a client. One write is one frame. */
    internal fun onWrite(fromAddress: String, frame: ByteArray) {
        air.framesCarried++
        val envelope = codec.decode(fromAddress, frame, Clock.System.now().toEpochMilliseconds()) ?: return
        _incomingMessages.tryEmit(envelope.toPeerMessage(fromAddress))
    }

    internal fun onClientGone(address: String) {
        if (clients.remove(address) == null) return
        codec.forget(address)
        publishClients()
    }

    override suspend fun sendToAll(messageId: String, body: String) {
        val envelope = textEnvelope(messageId, body)
        clients.values.toList().forEach { sendEnvelope(it, envelope) }
    }

    override suspend fun sendTo(transportId: String, messageId: String, body: String) {
        val central = clients[transportId] ?: error("Client $transportId is not connected")
        sendEnvelope(central, textEnvelope(messageId, body))
    }

    override suspend fun sendReadReceipt(transportId: String, messageId: String) {
        val central = clients[transportId] ?: return
        sendEnvelope(central, Envelope.ReadReceipt(senderId = prefs.localPeerId, messageId = messageId))
    }

    private fun textEnvelope(messageId: String, body: String) = Envelope.Text(
        senderId = prefs.localPeerId,
        messageId = messageId,
        sentAt = Clock.System.now().toEpochMilliseconds(),
        body = body,
    )

    private suspend fun sendEnvelope(central: SimulatedCentral, envelope: Envelope) {
        codec.encode(envelope, air.frameSize).forEach { frame ->
            air.framesCarried++
            central.onNotification(frame)
            delay(air.frameIntervalMillis)
        }
    }

    private fun publishClients() {
        _connectedClients.value = clients.keys.map { ConnectedClient(identifier = it, name = null) }
    }

    override fun release() = stopAdvertising()
}

/**
 * @param scope runs the single frame-decoding collector, as `KableCentralController`'s own
 *   scope does. Not `backgroundScope`; see [SimulatedDevice].
 */
class SimulatedCentral(
    private val air: SimulatedAir,
    val address: String,
    private val prefs: AppPreferences,
    private val scope: CoroutineScope,
) : BleController {

    private val _scannedDevices = MutableStateFlow<List<BleDevice>>(emptyList())
    override val scannedDevices: StateFlow<List<BleDevice>> = _scannedDevices.asStateFlow()

    private val _connectionState = MutableStateFlow(ConnectionState.Disconnected)
    override val connectionState: StateFlow<ConnectionState> = _connectionState.asStateFlow()

    private val _connectedDeviceId = MutableStateFlow<String?>(null)
    override val connectedDeviceId: StateFlow<String?> = _connectedDeviceId.asStateFlow()

    override val reconnectAttempt: StateFlow<Int> = MutableStateFlow(0)
    override val rssi: StateFlow<Int?> = MutableStateFlow(null)

    private val _lastError = MutableStateFlow<String?>(null)
    override val lastError: StateFlow<String?> = _lastError.asStateFlow()

    private var nextMessageId = 0
    private val codec = ProtocolCodec(nextMessageId = { nextMessageId++ })

    private val connection = MutableStateFlow<SimulatedPeripheralServer?>(null)

    /** Notifications from the connected server, as the radio would deliver them. */
    private val notifications = MutableSharedFlow<ByteArray>(extraBufferCapacity = 1024)

    override val incomingMessages: Flow<PeerMessage> = inboundMessages(
        connection = connection.map { server ->
            server?.let {
                InboundConnection(
                    transportId = it.address,
                    // Subscribing is the CCCD write: only now can the server reach us.
                    frames = notifications.onSubscription { it.onSubscribed(this@SimulatedCentral) },
                )
            }
        },
        codec = codec,
        scope = scope,
        onStreamError = { e -> _lastError.value = "Lost message stream: ${e.message}" },
    )

    internal fun onNotification(frame: ByteArray) {
        notifications.tryEmit(frame)
    }

    /** The server went away (stopped, or out of range). No auto-reconnect is simulated. */
    internal fun onLinkLost() {
        val server = connection.value ?: return
        connection.value = null
        codec.forget(server.address)
        _connectedDeviceId.value = null
        _connectionState.value = ConnectionState.Disconnected
    }

    override suspend fun connect(deviceId: String) {
        val server = air.advertising[deviceId]
        if (server == null) {
            _lastError.value = "Device $deviceId is not in range"
            return
        }
        _connectionState.value = ConnectionState.Connecting
        _connectedDeviceId.value = deviceId
        server.accept(this)
        connection.value = server
        _connectionState.value = ConnectionState.Connected
        // As KableCentralController.onConnected: tell the peer who we are.
        writeEnvelope(server, Envelope.Profile(senderId = prefs.localPeerId, displayName = prefs.displayName.first()))
    }

    override suspend fun disconnect() {
        val server = connection.value ?: return
        server.onClientGone(address)
        onLinkLost()
    }

    override fun disconnectIntentionally() {
        scope.launch { disconnect() }
    }

    override suspend fun send(messageId: String, body: String) {
        val server = connection.value ?: error("Not connected")
        writeEnvelope(
            server,
            Envelope.Text(
                senderId = prefs.localPeerId,
                messageId = messageId,
                sentAt = Clock.System.now().toEpochMilliseconds(),
                body = body,
            ),
        )
    }

    override suspend fun sendReadReceipt(messageId: String) {
        val server = connection.value ?: return
        writeEnvelope(server, Envelope.ReadReceipt(senderId = prefs.localPeerId, messageId = messageId))
    }

    override suspend fun sendTypingIndicator(isTyping: Boolean) {
        val server = connection.value ?: return
        writeEnvelope(server, Envelope.Typing(senderId = prefs.localPeerId, isTyping = isTyping))
    }

    private suspend fun writeEnvelope(server: SimulatedPeripheralServer, envelope: Envelope) {
        codec.encode(envelope, air.frameSize).forEach { frame ->
            server.onWrite(address, frame)
            delay(air.frameIntervalMillis)
        }
    }

    // Scanning just lists whoever is advertising; holds are not modelled.
    override fun startScan() = refreshScan()
    override fun stopScan() {}
    override fun setScanHold(holder: String, active: Boolean) {
        if (active) refreshScan()
    }

    private fun refreshScan() {
        val now = Clock.System.now().toEpochMilliseconds()
        _scannedDevices.value = air.advertising.keys.map {
            BleDevice(identifier = it, name = null, rssi = -50, lastSeenAt = now)
        }
    }

    override fun clearError() {
        _lastError.value = null
    }

    override fun enableAutoReconnect(enabled: Boolean) {}
    override fun release() {}
}
