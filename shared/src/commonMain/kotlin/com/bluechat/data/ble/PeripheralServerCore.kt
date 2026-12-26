package com.bluechat.data.ble

import com.bluechat.data.identity.LinkGate
import com.bluechat.data.protocol.Envelope
import com.bluechat.data.protocol.ProtocolCodec
import com.bluechat.data.protocol.toPeerMessage
import com.bluechat.domain.model.ConnectedClient
import com.bluechat.domain.model.PeerMessage
import com.bluechat.domain.identity.LocalIdentity
import com.bluechat.domain.repository.AppPreferences
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Clock

/**
 * Everything the GATT server does that is not a Bluetooth API call, shared by
 * `AndroidBlePeripheralServer`, `IosBlePeripheralServer` and the simulated server in tests.
 *
 * It owns the list of connected clients, decodes what they write, runs each client's handshake
 * (M3: a [LinkGate] per client decides who it is and lets through only what that peer sent),
 * and turns outgoing envelopes into frames sent one after another. The
 * platform classes are left with the radio: they translate Bluetooth callbacks into calls on
 * this class and implement [Transport] for sending one frame.
 *
 * The two servers used to carry their own copies of this, and they had drifted apart: iOS never
 * noticed a client leave, and sent frames into a full transmit queue where they were dropped.
 *
 * **Threading.** All state lives on [confined], a single-threaded dispatcher (the main thread
 * on iOS, where CoreBluetooth calls back; a serial background dispatcher on Android, whose
 * callbacks arrive on binder threads). The callback methods below may be called from any
 * thread: they hop onto [confined] and run in the order they were called. Outgoing messages
 * are serialized by a lock, so the frames of two messages never interleave.
 *
 * @param C the platform's handle for one client (`BluetoothDevice`, `CBCentral`, ...).
 * @param scope where profile announcements and callback work run.
 * @param reportError receives failures of best-effort sends (profile, read receipt), which
 *   have no caller to throw to. The platform server shows these as its `lastError`.
 * @param retractError withdraws a message this core reported, once its cause is gone, but only
 *   if it is still the one showing: `lastError.compareAndSet(message, null)`.
 * @param linkMemory where finished handshakes are kept for a relaunched process ([resumeClients]);
 *   iOS only.
 */
internal class PeripheralServerCore<C : Any>(
    private val preferences: AppPreferences,
    private val identity: LocalIdentity,
    private val transport: Transport<C>,
    private val confined: CoroutineDispatcher,
    private val scope: CoroutineScope,
    private val reportError: (String) -> Unit,
    private val linkMemory: LinkMemory? = null,
    private val retractError: (String) -> Unit = {},
) {

    /** The platform's half: how to reach one client. */
    interface Transport<C> {
        /**
         * Bytes that fit in one notification to [client], header included. The core caps this
         * at [MAX_ATT_VALUE_SIZE], so a transport that derives it from the MTU cannot hand
         * back a frame the stack will reject.
         */
        fun maxFrameSize(client: C): Int

        /**
         * Hands one frame to the Bluetooth stack for [client], suspending until the stack has
         * room for the next one. Called on the confined dispatcher, one frame at a time.
         */
        suspend fun send(client: C, frame: ByteArray)
    }

    /**
     * [transportName] is whatever the platform knows (Android: the adapter name; iOS: nothing).
     * [profileName] is what the client announced in its `Profile`, and wins: it is the name
     * the user chose, and the one the rest of the app shows.
     */
    private inner class Client(val handle: C, val transportName: String?) {
        var profileName: String? = null
        val name: String? get() = profileName ?: transportName

        var gate = LinkGate(identity)
            private set

        /** Notifications enabled: only now can anything reach it. */
        var subscribed = false

        /** It asked for our profile before it could receive one; send it on subscribe. */
        var owesProfile = false

        /** Our Hello went out. The profile must follow it, or the client's gate refuses it. */
        var helloSent = CompletableDeferred<Unit>()
            private set

        /**
         * Our profile reached it. Its gate drops everything from us before that, so nothing
         * else is sent until then.
         */
        var profileSent = CompletableDeferred<Unit>()
            private set

        /**
         * Its profile was admitted: we know who it is and, on a sealed link, have keys we can
         * trust (F1). Nothing but the handshake goes out before.
         */
        var peerAdmitted = CompletableDeferred<Unit>()
            private set

        /**
         * A new handshake under a known transport id: the phone reconnected before we heard the
         * old link go. Everything learned on the old link is dropped, and nothing is sent until
         * the new one subscribes -- it writes its Hello before it does.
         */
        fun newLink() {
            gate = LinkGate(identity)
            subscribed = false
            owesProfile = false
            helloSent = CompletableDeferred()
            profileSent = CompletableDeferred()
            peerAdmitted = CompletableDeferred()
        }
    }

    private val clients = linkedMapOf<String, Client>()

    /** Clients whose identity check failed (M3); the message stays while any of them is here. */
    private val failedIdentity = mutableSetOf<String>()

    private var nextMessageId = 0
    private val codec = ProtocolCodec(nextMessageId = { nextMessageId++ })

    private val sendLock = Mutex()

    private val _connectedClients = MutableStateFlow<List<ConnectedClient>>(emptyList())
    val connectedClients: StateFlow<List<ConnectedClient>> = _connectedClients.asStateFlow()

    private val _incomingMessages = MutableSharedFlow<PeerMessage>(extraBufferCapacity = 64)
    val incomingMessages: Flow<PeerMessage> = _incomingMessages.asSharedFlow()

    // --- Callbacks from the platform. Safe to call from any thread. ---------------------------

    /** A client connected. Android knows this from the link; iOS only from the first write or subscribe. */
    fun clientConnected(id: String, handle: C, name: String? = null) = onConfined {
        add(id, handle, name)
    }

    /**
     * A client enabled notifications (the CCCD write). This, not the connection coming up, is
     * the first moment a notification can reach it, so this is where our handshake starts: our
     * Hello, then our profile if the client already asked for it.
     */
    fun clientSubscribed(id: String, handle: C, name: String? = null) = onConfined {
        add(id, handle, name)
        val client = clients.getValue(id)
        if (client.subscribed) return@onConfined
        client.subscribed = true
        val answer = client.owesProfile
        client.owesProfile = false
        scope.launch {
            send(id, client.gate.hello(), Mode.BestEffort)
            client.helloSent.complete(Unit)
            if (answer) sendProfileTo(id, client)
        }
    }

    /**
     * A client went away: disconnected (Android), or turned notifications off, which is
     * CoreBluetooth's only signal that a central has gone (iOS).
     */
    fun clientGone(id: String) = onConfined {
        linkMemory?.forget(id)
        identityCleared(id)
        retractError(HANDSHAKE_TIMEOUT_MESSAGE)
        if (clients.remove(id) != null) {
            codec.forget(id)
            publish()
        }
    }

    /** The server stopped, or Bluetooth turned off: every connection is gone. */
    fun allClientsGone() = onConfined {
        linkMemory?.forgetAll()
        failedIdentity.clear()
        retractError(IDENTITY_FAILED_MESSAGE)
        retractError(HANDSHAKE_TIMEOUT_MESSAGE)
        clients.keys.forEach(codec::forget)
        clients.clear()
        publish()
    }

    /**
     * One write from a client. One write is one frame; a message may span several. A client
     * that writes without having been seen yet is added (iOS has no connect callback).
     */
    fun frameReceived(id: String, handle: C, frame: ByteArray, name: String? = null) = onConfined {
        add(id, handle, name)
        val envelope = codec.decode(id, frame, Clock.System.now().toEpochMilliseconds()) ?: return@onConfined
        val client = clients.getValue(id)
        if (envelope is Envelope.Hello && client.gate.handshakeStarted) {
            bleLog("Server", "new handshake from $id on a link we thought was up; starting over")
            client.newLink()
            linkMemory?.forget(id)
        }
        val admission = client.gate.admit(envelope)
        admission.refused?.let { bleLog("Server", "refused from $id: $it") }
        if (admission.identityFailure) {
            // Not only the log (M3): the user should know why a connected phone says nothing.
            failedIdentity += id
            reportError(IDENTITY_FAILED_MESSAGE)
        }
        if (admission.answerWithProfile) {
            if (client.subscribed) scope.launch { sendProfileTo(id, client) } else client.owesProfile = true
        }
        val admitted = admission.deliver ?: return@onConfined
        if (admitted is Envelope.Profile) {
            identityCleared(id)
            nameClient(id, admitted.displayName)
            linkMemory?.remember(
                id,
                RememberedLink(admitted.senderId, client.gate.verified, client.profileName, client.gate.exportSession()),
            )
            client.peerAdmitted.complete(Unit)
        }
        admitted.toPeerMessage(id)?.let(_incomingMessages::tryEmit)
    }

    /**
     * The process was relaunched by the operating system, which kept these clients' connections
     * (iOS state restoration). Those of them whose handshake finished before, per [linkMemory],
     * are taken up as they were: subscribed, with both profiles exchanged. They will not send
     * another Hello, and without this the write that woke us would be refused. Whatever the
     * memory holds beyond [carriedOver] is gone, and forgotten.
     *
     * Call it before any frame of theirs arrives (CoreBluetooth reports the restored state first).
     */
    fun resumeClients(carriedOver: Map<String, C>) = onConfined {
        val memory = linkMemory ?: return@onConfined
        val remembered = memory.recall()
        remembered.keys.filter { it !in carriedOver }.forEach(memory::forget)
        for ((id, handle) in carriedOver) {
            val link = remembered[id] ?: continue
            if (id in clients) continue
            val client = Client(handle, transportName = null)
            if (!client.gate.resume(link.peerId, link.verified, link.session)) {
                // Unsealed, it would refuse the client's sealed writes and be refused in turn.
                bleLog("Server", "the remembered keys of $id are unreadable; not resuming its link")
                memory.forget(id)
                continue
            }
            // One epoch on, so a second relaunch counts above whatever this process sends.
            memory.remember(id, link.copy(session = client.gate.exportSession()))
            client.profileName = link.name
            client.subscribed = true
            client.helloSent.complete(Unit)
            client.profileSent.complete(Unit)
            client.peerAdmitted.complete(Unit)
            clients[id] = client
            bleLog("Server", "resumed the link of $id after a relaunch")
        }
        publish()
    }

    // --- Sending. ---------------------------------------------------------------------------

    /** @throws IllegalStateException if [id] is not connected, or leaves part-way. */
    suspend fun sendTo(id: String, messageId: String, body: String, conversationId: String? = null) {
        if (!awaitHandshake(id)) {
            // The chat screen only marks the message Failed; this says why. Retracted when the
            // client gets our profile (sendProfileTo) or leaves.
            if (withContext(confined) { id in clients }) reportError(HANDSHAKE_TIMEOUT_MESSAGE)
            error(HANDSHAKE_TIMEOUT_MESSAGE)
        }
        send(id, textEnvelope(messageId, body, conversationId), Mode.Required)
    }

    /**
     * @return how many clients received the whole message: 0 when nobody is connected. One
     * client leaving or failing part-way is reported and skipped, not an error for the rest.
     */
    suspend fun sendToAll(messageId: String, body: String): Int {
        val envelope = textEnvelope(messageId, body)
        val ids = withContext(confined) { clients.keys.toList() }
        return ids.count { awaitHandshake(it) && send(it, envelope, Mode.BestEffort) }
    }

    /** Best effort: does nothing if [id] is no longer connected. */
    suspend fun sendReadReceipt(id: String, messageId: String) {
        if (!awaitHandshake(id)) return
        send(id, Envelope.ReadReceipt(senderId = identity.peerId, messageId = messageId), Mode.BestEffort)
    }

    private suspend fun sendProfileTo(id: String, client: Client) {
        client.helloSent.await()
        val profile = client.gate.profile(preferences.displayName.first())
        if (send(id, profile, Mode.BestEffort)) {
            client.profileSent.complete(Unit)
            retractError(HANDSHAKE_TIMEOUT_MESSAGE)
        }
    }

    /**
     * Waits, up to [HANDSHAKE_TIMEOUT_MILLIS], until [id] has our profile and we have its.
     * `false` if that does not happen in time, or it is not connected: anything we sent before
     * would be dropped, and on a sealed link we would not yet trust the keys (F1).
     */
    private suspend fun awaitHandshake(id: String): Boolean {
        val client = withContext(confined) { clients[id] } ?: return false
        return withTimeoutOrNull(HANDSHAKE_TIMEOUT_MILLIS) {
            client.profileSent.await()
            client.peerAdmitted.await()
        } != null
    }

    private fun textEnvelope(messageId: String, body: String, conversationId: String? = null) = Envelope.Text(
        senderId = identity.peerId,
        messageId = messageId,
        sentAt = Clock.System.now().toEpochMilliseconds(),
        body = body,
        conversationId = conversationId,
    )

    private enum class Mode {
        /** A missing client and transport errors both reach the caller. */
        Required,

        /** Nothing reaches the caller; transport errors go to [reportError]. */
        BestEffort,
    }

    /**
     * Sends one envelope to one client, frame by frame. The client is looked up again before
     * every frame: one that leaves part-way gets nothing more, and in [Mode.Required] the
     * caller hears about it rather than marking a half-sent message Sent.
     */
    /** @return whether [id] received every frame. */
    private suspend fun send(id: String, envelope: Envelope, mode: Mode): Boolean {
        return try {
            sendLock.withLock {
                withContext(confined) {
                    val first = clients[id] ?: return@withContext missing(id, mode)
                    // Sealed here, under the lock, so counters go out in the order they were taken.
                    // Capped here rather than in each transport: a frame over the 512-octet
                    // attribute limit is rejected, and the Android server's `mtu - 3` is 514
                    // at the MTU we negotiate (defect #22, the server half).
                    val frameSize = transport.maxFrameSize(first.handle).coerceAtMost(MAX_ATT_VALUE_SIZE)
                    val frames = codec.encode(first.gate.seal(envelope), frameSize)
                    for (frame in frames) {
                        val client = clients[id] ?: return@withContext missing(id, mode)
                        transport.send(client.handle, frame)
                    }
                    true
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (mode != Mode.BestEffort) throw e
            reportError("Could not send to $id: ${e.message ?: e::class.simpleName}")
            false
        }
    }

    private fun missing(id: String, mode: Mode): Boolean {
        if (mode == Mode.Required) error("Client $id is not connected")
        return false
    }

    // --- Internals, all on [confined]. ---------------------------------------------------------

    private fun add(id: String, handle: C, name: String?) {
        if (id in clients) return
        clients[id] = Client(handle, name)
        publish()
    }

    private fun nameClient(id: String, displayName: String) {
        val client = clients[id] ?: return
        val name = displayName.takeIf { it.isNotBlank() }
        if (client.profileName == name) return
        client.profileName = name
        publish()
    }

    /** [id] proved itself, or left: the identity message goes once no failed client is left. */
    private fun identityCleared(id: String) {
        if (failedIdentity.remove(id) && failedIdentity.isEmpty()) retractError(IDENTITY_FAILED_MESSAGE)
    }

    private fun publish() {
        _connectedClients.value = clients.map { (id, client) -> ConnectedClient(identifier = id, name = client.name) }
    }

    private fun onConfined(block: () -> Unit) {
        scope.launch(confined) { block() }
    }

    companion object {
        /** How long a send waits for a client that has just connected to finish its handshake. */
        const val HANDSHAKE_TIMEOUT_MILLIS = 5_000L

        const val IDENTITY_FAILED_MESSAGE =
            "A phone connected to you failed the identity check, so Bluechat ignores what it sends."
        const val HANDSHAKE_TIMEOUT_MESSAGE =
            "That phone has not finished the identity check yet, so the message was not sent. " +
                "Try again in a moment."
    }
}
