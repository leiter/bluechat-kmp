package com.bluechat.data.ble.simulated

import com.bluechat.domain.interaction.InteractionDraft
import com.bluechat.data.ble.InboundConnection
import com.bluechat.data.ble.PeripheralServerCore
import com.bluechat.data.ble.inboundMessages
import com.bluechat.data.ble.bleLog
import com.bluechat.data.identity.AuthorSignature
import com.bluechat.data.identity.LinkGate
import com.bluechat.data.protocol.Envelope
import com.bluechat.data.protocol.ProtocolCodec
import com.bluechat.domain.model.BleDevice
import com.bluechat.domain.model.ConnectedClient
import com.bluechat.domain.model.ConnectionState
import com.bluechat.domain.model.PeerMessage
import com.bluechat.domain.model.ServerState
import com.bluechat.domain.identity.LocalIdentity
import com.bluechat.domain.repository.AppPreferences
import com.bluechat.domain.repository.BleController
import com.bluechat.domain.repository.BlePeripheralServer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onSubscription
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Clock

/*
 * An in-memory Bluetooth link. Two uses: end-to-end tests that run two or more complete app
 * stacks against each other without a radio (commonTest/e2e), and demo mode, which lets the
 * app run in a simulator or emulator, where there is no Bluetooth.
 *
 * What is real: everything above the transport (coordinator, repositories, ViewModels), the
 * wire format (ProtocolCodec: JSON envelopes split into frames and reassembled), the server's
 * logic (the same `PeripheralServerCore` as the Android and iOS servers), and the client's
 * frame-to-message path (the same `inboundMessages` helper as KableCentralController).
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
 *  - the handshake (M3, `LinkGate`): the server sends its Hello only once the client has
 *    subscribed to notifications (the CCCD write), which is when a real notification can first
 *    reach the client; the client sends its Hello right after connecting
 *    (KableCentralController.onConnected); each answers the other's Hello with a signed profile,
 *    and sends nothing else before that;
 *  - `send` (client) and `sendTo` (server) throw when the peer is not connected, while
 *    receipts and typing silently do nothing.
 */

/** The shared medium. Servers become reachable by advertising on it. */
class SimulatedAir(
    /** Bytes per frame, header included. 20 is the worst case: the default ATT MTU of 23. */
    val frameSize: Int = 20,
    /** Virtual time between two frames on the air. */
    val frameIntervalMillis: Long = 1,
    /**
     * How often a client's scan re-reports who is advertising while someone holds the scan,
     * so presence ("nearby") stays fresh. 0 reports once per hold, which is what tests want:
     * an endless refresh loop would never let `advanceUntilIdle()` return.
     */
    val scanRefreshMillis: Long = 0,
) {
    internal val advertising = mutableMapOf<String, SimulatedPeripheralServer>()

    /** Total frames that crossed the air, in either direction. */
    var framesCarried: Int = 0
        internal set
}

/**
 * The server role. All of its logic is the production [PeripheralServerCore]; only the
 * "radio" ([PeripheralServerCore.Transport]) is simulated.
 *
 * @param scope where the core runs. In tests, not `backgroundScope`, which
 *   `advanceUntilIdle()` does not drain.
 * @param confined a single-threaded dispatcher for the core's state (see [PeripheralServerCore]).
 * @param advertisedName the name a scanning client sees, as a real scan response carries one.
 */
class SimulatedPeripheralServer(
    private val air: SimulatedAir,
    val address: String,
    prefs: AppPreferences,
    identity: LocalIdentity,
    scope: CoroutineScope,
    confined: CoroutineDispatcher,
    val advertisedName: String? = null,
    /** M4: who else a group message reaches. No relay unless a test or the app wires one in. */
    private val groupAudience: suspend (String, String) -> List<String> = { _, _ -> emptyList() },
    /** M4 (D3): holds a hosted group message for members that were away. */
    private val spoolGroupMessage: suspend (Envelope.Relayable) -> Unit = {},
    /** M4 (D3): what a member asking to catch up is owed. */
    private val groupBacklog: suspend (String, String, Long) -> List<Envelope.Relayable> = { _, _, _ -> emptyList() },
) : BlePeripheralServer {

    private val _serverState = MutableStateFlow(ServerState.Idle)
    override val serverState: StateFlow<ServerState> = _serverState.asStateFlow()

    private val _lastError = MutableStateFlow<String?>(null)
    override val lastError: StateFlow<String?> = _lastError.asStateFlow()

    private val core = PeripheralServerCore(
        preferences = prefs,
        identity = identity,
        groupAudience = groupAudience,
        spoolGroupMessage = spoolGroupMessage,
        groupBacklog = groupBacklog,
        transport = object : PeripheralServerCore.Transport<SimulatedCentral> {
            override fun maxFrameSize(client: SimulatedCentral) = air.frameSize

            override suspend fun send(client: SimulatedCentral, frame: ByteArray) {
                air.framesCarried++
                client.onNotification(frame)
                delay(air.frameIntervalMillis)
            }
        },
        confined = confined,
        scope = scope,
        reportError = { _lastError.value = it },
        retractError = { _lastError.compareAndSet(it, null) },
    )

    override val connectedClients: StateFlow<List<ConnectedClient>> = core.connectedClients
    override val incomingMessages: Flow<PeerMessage> = core.incomingMessages

    /** Clients currently linked, so stopping the server can tell them. */
    private val linked = mutableMapOf<String, SimulatedCentral>()

    override fun startAdvertising() {
        air.advertising[address] = this
        _serverState.value = ServerState.Advertising
    }

    override fun stopAdvertising() {
        air.advertising.remove(address)
        linked.values.toList().forEach { it.onLinkLost() }
        linked.clear()
        core.allClientsGone()
        _serverState.value = ServerState.Idle
    }

    internal fun accept(central: SimulatedCentral) {
        linked[central.address] = central
        core.clientConnected(central.address, central)
    }

    /** The client enabled notifications (the CCCD write). */
    internal fun onSubscribed(central: SimulatedCentral) {
        core.clientSubscribed(central.address, central)
    }

    /** One write from a client. One write is one frame. */
    internal fun onWrite(from: SimulatedCentral, frame: ByteArray) {
        air.framesCarried++
        core.frameReceived(from.address, from, frame)
    }

    internal fun onClientGone(address: String) {
        linked.remove(address)
        core.clientGone(address)
    }

    override suspend fun sendToAll(messageId: String, body: String) = core.sendToAll(messageId, body)

    override suspend fun sendTo(peerId: String, messageId: String, body: String, conversationId: String?) =
        core.sendTo(peerId, messageId, body, conversationId)

    override suspend fun sendToGroup(conversationId: String, messageId: String, body: String): Int =
        core.sendToGroup(conversationId, messageId, body)

    override suspend fun sendGroupRead(
        peerId: String,
        conversationId: String,
        messageId: String,
        readers: Int,
        members: Int,
    ) = core.sendGroupRead(peerId, conversationId, messageId, readers, members)

    override suspend fun sendInteractionToGroup(draft: InteractionDraft): Int =
        core.sendInteractionToGroup(draft)

    override suspend fun sendInteractionTo(peerId: String, draft: InteractionDraft) =
        core.sendInteractionTo(peerId, draft)

    override suspend fun sendConversationUpdate(peerId: String, conversationId: String, title: String?) =
        core.sendConversationUpdate(peerId, conversationId, title)

    override suspend fun announceDeparture(conversationId: String, memberId: String) =

        core.announceDeparture(conversationId, memberId)


    override suspend fun sendGroupInvite(
        peerId: String,
        conversationId: String,
        title: String?,
        members: List<String>,
    ) = core.sendGroupInvite(peerId, conversationId, title, members)

    override suspend fun sendReadReceipt(peerId: String, messageId: String, conversationId: String?) =
        core.sendReadReceipt(peerId, messageId, conversationId)

    override fun release() = stopAdvertising()
}

/**
 * @param scope runs the single frame-decoding collector, as `KableCentralController`'s own
 *   scope does. In tests, not `backgroundScope`; see [SimulatedPeripheralServer].
 */
class SimulatedCentral(
    private val air: SimulatedAir,
    val address: String,
    private val prefs: AppPreferences,
    private val identity: LocalIdentity,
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

    /** The current link's handshake, as `KableCentralController.Link` carries one (M3). */
    private class Handshake(identity: LocalIdentity) {
        val gate = LinkGate(identity)
        val helloSent = CompletableDeferred<Unit>()
        val profileSent = CompletableDeferred<Unit>()
        val peerAdmitted = CompletableDeferred<Unit>()
    }

    private var handshake: Handshake? = null

    /** Notifications from the connected server, as the radio would deliver them. */
    private val notifications = MutableSharedFlow<ByteArray>(extraBufferCapacity = 1024)

    override val incomingMessages: Flow<PeerMessage> = inboundMessages(
        connection = connection.map { server ->
            server?.let {
                val link = handshake
                InboundConnection(
                    transportId = it.address,
                    // Subscribing is the CCCD write: only now can the server reach us.
                    frames = notifications.onSubscription { it.onSubscribed(this@SimulatedCentral) },
                    admit = { envelope -> link?.let { h -> admit(h, it, envelope) } },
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
        handshake = null
        codec.forget(server.address)
        _connectedDeviceId.value = null
        _connectionState.value = ConnectionState.Disconnected
    }

    // The simulated link has no addresses to rotate, so the identity hint has nothing to add.
    override suspend fun connect(deviceId: String, advertisedName: String?) {
        val server = air.advertising[deviceId]
        if (server == null) {
            _lastError.value = "Device $deviceId is not in range"
            return
        }
        _connectionState.value = ConnectionState.Connecting
        _connectedDeviceId.value = deviceId
        val link = Handshake(identity)
        handshake = link
        server.accept(this)
        connection.value = server
        _connectionState.value = ConnectionState.Connected
        // As KableCentralController.onConnected: the handshake starts with our Hello.
        writeEnvelope(server, link.gate.hello())
        link.helloSent.complete(Unit)
    }

    private fun admit(link: Handshake, server: SimulatedPeripheralServer, envelope: Envelope): Envelope? {
        val admission = link.gate.admit(envelope)
        admission.refused?.let { bleLog("Simulated", "refused from ${server.address}: $it") }
        if (admission.deliver is Envelope.Profile) link.peerAdmitted.complete(Unit)
        if (admission.answerWithProfile) {
            scope.launch {
                link.helloSent.await()
                if (handshake !== link) return@launch
                writeEnvelope(server, link.gate.profile(prefs.displayName.first()))
                link.profileSent.complete(Unit)
            }
        }
        return admission.deliver
    }

    /** As `KableCentralController.handshakenLink`: the server, once it has our profile. */
    private suspend fun handshakenServer(): SimulatedPeripheralServer? {
        val server = connection.value ?: return null
        val link = handshake ?: return null
        return withTimeoutOrNull(HANDSHAKE_TIMEOUT_MILLIS) {
            link.profileSent.await()
            link.peerAdmitted.await()
        }?.let { server }
    }

    override suspend fun disconnect() {
        val server = connection.value ?: return
        server.onClientGone(address)
        onLinkLost()
    }

    override fun disconnectIntentionally() {
        scope.launch { disconnect() }
    }

    override suspend fun send(messageId: String, body: String, conversationId: String?) {
        connection.value ?: error("Not connected")
        val server = handshakenServer() ?: error("The other phone has not confirmed who it is yet")
        val text = Envelope.Text(
            senderId = identity.peerId,
            messageId = messageId,
            sentAt = Clock.System.now().toEpochMilliseconds(),
            body = body,
            conversationId = conversationId,
        )
        // Signed as the real transports do (M4, D10), so the e2e tests exercise the same path.
        writeEnvelope(server, if (conversationId == null) text else AuthorSignature.sign(identity, text))
    }

    override suspend fun sendReadReceipt(messageId: String, conversationId: String?) {
        val server = handshakenServer() ?: return
        writeEnvelope(
            server,
            Envelope.ReadReceipt(
                senderId = identity.peerId,
                messageId = messageId,
                conversationId = conversationId,
            ),
        )
    }

    override suspend fun sendInteraction(draft: InteractionDraft): Boolean {
        val server = handshakenServer() ?: return false
        val event = Envelope.Interaction(
            senderId = identity.peerId,
            interactionId = draft.interactionId,
            kind = draft.kind,
            messageId = draft.messageId,
            sentAt = draft.sentAt,
            event = draft.event,
            conversationId = draft.conversationId,
        )
        writeEnvelope(
            server,
            if (draft.conversationId == null) event else AuthorSignature.sign(identity, event),
        )
        return true
    }

    override suspend fun sendConversationUpdate(conversationId: String, title: String?) {
        val server = handshakenServer() ?: return
        writeEnvelope(
            server,
            Envelope.ConversationUpdate(identity.peerId, conversationId = conversationId, title = title),
        )
    }

    override suspend fun sendGroupLeave(conversationId: String, memberId: String): Boolean {
        val server = handshakenServer() ?: return false
        writeEnvelope(
            server,
            Envelope.GroupLeave(identity.peerId, conversationId = conversationId, memberId = memberId),
        )
        return true
    }

    override suspend fun sendGroupSync(conversationId: String, since: Long) {
        val server = handshakenServer() ?: return
        writeEnvelope(server, Envelope.Sync(identity.peerId, conversationId = conversationId, since = since))
    }

    override suspend fun sendTypingIndicator(isTyping: Boolean) {
        val server = connection.value
            ?.takeIf { handshake?.let { it.profileSent.isCompleted && it.peerAdmitted.isCompleted } == true }
            ?: return
        writeEnvelope(server, Envelope.Typing(senderId = identity.peerId, isTyping = isTyping))
    }

    private suspend fun writeEnvelope(server: SimulatedPeripheralServer, envelope: Envelope) {
        val wire = handshake?.gate?.seal(envelope) ?: envelope
        codec.encode(wire, air.frameSize).forEach { frame ->
            server.onWrite(this, frame)
            delay(air.frameIntervalMillis)
        }
    }

    // Scanning lists whoever is advertising, for as long as at least one holder wants it.
    private val scanHolders = mutableSetOf<String>()
    private var scanRefreshJob: Job? = null

    override fun startScan() = setScanHold(SCAN_HOLDER_PICKER, true)
    override fun stopScan() = setScanHold(SCAN_HOLDER_PICKER, false)

    override fun setScanHold(holder: String, active: Boolean) {
        if (active) scanHolders += holder else scanHolders -= holder
        if (scanHolders.isEmpty()) {
            scanRefreshJob?.cancel()
            scanRefreshJob = null
            return
        }
        refreshScan()
        if (air.scanRefreshMillis > 0 && scanRefreshJob?.isActive != true) {
            scanRefreshJob = scope.launch {
                while (true) {
                    delay(air.scanRefreshMillis)
                    refreshScan()
                }
            }
        }
    }

    private fun refreshScan() {
        val now = Clock.System.now().toEpochMilliseconds()
        _scannedDevices.value = air.advertising.values.map {
            BleDevice(identifier = it.address, name = it.advertisedName, rssi = -50, lastSeenAt = now)
        }
    }

    override fun clearError() {
        _lastError.value = null
    }

    override fun enableAutoReconnect(enabled: Boolean) {}
    override fun release() {}

    private companion object {
        const val SCAN_HOLDER_PICKER = "picker"
        const val HANDSHAKE_TIMEOUT_MILLIS = 5_000L
    }
}
