package com.bluechat.data.ble

import com.bluechat.data.identity.AuthorSignature
import com.bluechat.data.identity.LinkGate
import com.bluechat.domain.interaction.InteractionDraft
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
import kotlinx.coroutines.flow.mapNotNull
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
    /**
     * Who else must receive a group message, besides its author: the other members of
     * [Envelope.Text.conversationId], when that is a group **this phone hosts**. Empty for
     * anything else, which is what makes a topic or a direct message not relayed.
     *
     * A lambda, not the conversation directory itself: the core knows links and identities, the
     * app knows what a conversation is, and keeping that out of here is what lets the relay be
     * tested without a database.
     */
    private val groupAudience: suspend (conversationId: String, author: String) -> List<String> =
        { _, _ -> emptyList() },
    /**
     * Keeps a group message this phone hosts, so a member that was away can be given it later
     * (M4 §4.4 step 3, D3). The **whole envelope**, because the author's signature is over its
     * exact fields -- `sentAt` among them, which the app's own message table does not keep.
     */
    private val spoolGroupMessage: suspend (Envelope.Relayable) -> Unit = {},
    /**
     * What a member asking to catch up is owed: every message this phone holds for
     * `conversationId` newer than `since`, oldest first. Empty unless this phone hosts that
     * group and the asker is in it -- a group's history is not public.
     */
    private val groupBacklog: suspend (conversationId: String, requester: String, since: Long) -> List<Envelope.Relayable> =
        { _, _, _ -> emptyList() },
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
            // The link and the identity meet here, and this is the only place they do. Settle
            // it now, so the rest of the app can pick a peer out of the client list by who
            // they are instead of guessing from the address they arrived on.
            dropStaleLinksFor(admitted.senderId, keep = id)
            publish()
        }
        admitted.toPeerMessage(id)?.let(_incomingMessages::tryEmit)
        // After the emit: the host keeps its own copy through the coordinator like any other
        // message, and relaying is extra (§4.4 step 2).
        if (admitted is Envelope.Relayable && admitted.conversationId != null) relayToGroup(admitted)
        if (admitted is Envelope.Sync) answerSync(id, admitted)
    }

    /**
     * Gives a member what it missed in one group (M4 §4.4 step 3, D3).
     *
     * Sent on this member's own link, so each envelope is re-sealed for it, and the authors'
     * signatures travel inside as in [relayToGroup] -- these are the authors' envelopes as they
     * arrived, not something rebuilt here, which is why they still verify.
     *
     * Whether this phone hosts the group, and whether the asker is in it, is [groupBacklog]'s
     * decision: nothing here is checked against the client list, because a member that is
     * entitled to the history is entitled to it whoever else is connected.
     */
    private fun answerSync(id: String, sync: Envelope.Sync) {
        scope.launch {
            val requester = withContext(confined) { clients[id]?.gate?.peerId } ?: return@launch
            for (text in groupBacklog(sync.conversationId, requester, sync.since)) {
                if (!send(id, text, Mode.BestEffort)) return@launch
            }
        }
    }

    /**
     * Passes a member's group message on to the rest of the group (M4 §4.4, decision D10).
     *
     * Clients cannot see each other, so this is the only way a group message travels. [send]
     * re-seals for each member's own link -- it has to, because every link has its own ephemeral
     * key -- and the author's `authorSignature` rides along inside, unchanged. That signature is
     * the only reason a member's [com.bluechat.data.identity.LinkGate] accepts an envelope whose
     * `senderId` is the author's rather than ours.
     *
     * Best effort per member, in its own coroutine: this runs off the back of a received frame,
     * and one member that has gone away must not hold up the others or the link it arrived on.
     * A member that is not connected gets nothing here -- store-and-forward (D3) is separate.
     */
    private fun relayToGroup(envelope: Envelope.Relayable) {
        val conversationId = envelope.conversationId ?: return
        scope.launch {
            val audience = groupAudience(conversationId, envelope.senderId)
            // An empty audience is how a topic, and a group somebody else hosts, are told
            // apart from one of ours -- so nothing is relayed or kept for those. It also means
            // a hosted group whose only other member wrote the message keeps nothing, there
            // being nobody to deliver to -- so if such a group later gains a member, there is
            // nothing held for them. A member added to a group that *did* have an audience is a
            // different case: the spool answers whoever is a member when they ask, so they are
            // given what was said before they joined. Untested, and a decision nobody has made.
            if (audience.isEmpty()) return@launch
            spoolGroupMessage(envelope)
            for (member in audience) {
                val id = withContext(confined) { linkFor(member) } ?: continue
                if (!awaitHandshake(id)) continue
                send(id, envelope, Mode.BestEffort)
            }
        }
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

    /**
     * Sends to the peer [peerId], over whichever link it is reachable on now.
     *
     * Addressed by identity, not by address: an address can be one the peer has already left,
     * and a send to a dead address is the mistake behind #26 and #27. Resolved at the moment
     * of sending, because a link that was right when the screen opened may not be.
     *
     * @throws IllegalStateException if [peerId] is not connected, or leaves part-way.
     */
    suspend fun sendTo(peerId: String, messageId: String, body: String, conversationId: String? = null) {
        val id = awaitLinkFor(peerId) ?: if (anyUnidentified()) {
            // A phone is connected and silent. Say so, for the same reason the timeout below
            // does: the chat only shows "Failed", and this is the one explanation the user
            // cannot guess (M3).
            reportError(HANDSHAKE_TIMEOUT_MESSAGE)
            error(HANDSHAKE_TIMEOUT_MESSAGE)
        } else {
            error("$peerId is not connected")
        }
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

    /**
     * One message to a whole group we host (M4 §4.4), kept for whoever is away (D3).
     *
     * The envelope is built **once** and signed once, then sent on each member's own link, which
     * re-seals it per link. Building it once is what makes the copy in the backlog the same
     * message the connected members got, down to `sentAt` -- which the signature covers.
     *
     * Our own group messages are spooled here, and not by [relayToGroup], which only ever sees
     * what arrives from somebody else. Without this a member that was away would be caught up on
     * every message except the host's.
     */
    suspend fun sendToGroup(conversationId: String, messageId: String, body: String): Int {
        val members = groupAudience(conversationId, identity.peerId)
        if (members.isEmpty()) return 0
        val envelope = textEnvelope(messageId, body, conversationId)
        spoolGroupMessage(envelope)
        val links = withContext(confined) { members.mapNotNull { linkFor(it) } }
        return links.count { awaitHandshake(it) && send(it, envelope, Mode.BestEffort) }
    }

    /**
     * One interaction event to a whole group we host (M6 §7), kept for whoever is away.
     *
     * The same shape as [sendToGroup] and for the same reason: built once, signed once, spooled
     * once, then sent on each member's own link. A second copy built per link would carry a
     * different `sentAt`, which the signature covers, so the backlog would hold a message the
     * connected members never saw.
     */
    suspend fun sendInteractionToGroup(draft: InteractionDraft): Int {
        val members = groupAudience(draft.conversationId ?: return 0, identity.peerId)
        if (members.isEmpty()) return 0
        val envelope = interactionEnvelope(draft)
        spoolGroupMessage(envelope)
        val links = withContext(confined) { members.mapNotNull { linkFor(it) } }
        return links.count { awaitHandshake(it) && send(it, envelope, Mode.BestEffort) }
    }

    /** One interaction event to a single peer: a topic, or the direct chat with it. */
    suspend fun sendInteractionTo(peerId: String, draft: InteractionDraft) {
        val id = linkFor(peerId) ?: return
        if (!awaitHandshake(id)) return
        send(id, interactionEnvelope(draft), Mode.BestEffort)
    }

    private fun interactionEnvelope(draft: InteractionDraft): Envelope.Interaction {
        val event = Envelope.Interaction(
            senderId = identity.peerId,
            interactionId = draft.interactionId,
            kind = draft.kind,
            messageId = draft.messageId,
            sentAt = draft.sentAt,
            event = draft.event,
            conversationId = draft.conversationId,
        )
        // Signed exactly when a message would be: a conversation of its own means it may be
        // relayed, and a relayed envelope is the only one whose sender the gate cannot vouch for.
        return if (draft.conversationId == null) event else AuthorSignature.sign(identity, event)
    }

    /** Tells an author how many members have read its group message (M4 step 4). */
    suspend fun sendGroupRead(
        peerId: String,
        conversationId: String,
        messageId: String,
        readers: Int,
        members: Int,
    ) {
        val id = withContext(confined) { linkFor(peerId) } ?: return
        if (!awaitHandshake(id)) return
        send(
            id,
            Envelope.GroupRead(
                senderId = identity.peerId,
                conversationId = conversationId,
                messageId = messageId,
                readers = readers,
                members = members,
            ),
            Mode.BestEffort,
        )
    }

    /** Tells one client it is in a group of ours (M4 §4.5). Addressed as [sendTo]. */
    /** M4 §4.3: tells [peerId] what a topic of ours it is in is called. */
    suspend fun sendConversationUpdate(peerId: String, conversationId: String, title: String?) {
        val id = withContext(confined) { linkFor(peerId) } ?: return
        if (!awaitHandshake(id)) return
        send(
            id,
            Envelope.ConversationUpdate(
                senderId = identity.peerId,
                conversationId = conversationId,
                title = title,
            ),
            Mode.BestEffort,
        )
    }

    suspend fun sendGroupInvite(
        peerId: String,
        conversationId: String,
        title: String?,
        members: List<String>,
    ) {
        val id = withContext(confined) { linkFor(peerId) } ?: return
        if (!awaitHandshake(id)) return
        send(
            id,
            Envelope.GroupInvite(
                senderId = identity.peerId,
                conversationId = conversationId,
                title = title,
                members = members,
            ),
            Mode.BestEffort,
        )
    }

    /**
     * M6: tells the group's remaining members that [memberId] has gone.
     *
     * Read back from the directory rather than taken from the caller, so it names exactly who
     * is in the group *now* -- the member has already been removed by the time this runs, which
     * is also why the leaver is not in the list and needs no excluding.
     */
    suspend fun announceDeparture(conversationId: String, memberId: String) {
        // `groupAudience` with ourselves as the author: everyone else in a group we host. The
        // leaver has already been removed by the time this runs, so they are not in it and need
        // no excluding -- and it returns empty for anything we do not host, which is the host
        // guard this path needs.
        for (member in groupAudience(conversationId, identity.peerId)) {
            val id = withContext(confined) { linkFor(member) } ?: continue
            if (!awaitHandshake(id)) continue
            send(
                id,
                Envelope.GroupLeave(
                    senderId = identity.peerId,
                    conversationId = conversationId,
                    memberId = memberId,
                ),
                Mode.BestEffort,
            )
        }
    }

    /** Best effort: does nothing if [peerId] is no longer connected. Addressed as [sendTo]. */
    suspend fun sendReadReceipt(peerId: String, messageId: String, conversationId: String? = null) {
        val id = withContext(confined) { linkFor(peerId) } ?: return
        if (!awaitHandshake(id)) return
        send(
            id,
            Envelope.ReadReceipt(
                senderId = identity.peerId,
                messageId = messageId,
                conversationId = conversationId,
            ),
            Mode.BestEffort,
        )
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

    /**
     * Signed when it belongs to a conversation (M4, D10), because such a message may be relayed
     * on by a host, and a member's gate believes a `senderId` that is not its link's peer only
     * with a signature. Signed here, where the envelope is built, rather than in
     * [LinkGate.seal], which runs again on every hop.
     */
    private fun textEnvelope(messageId: String, body: String, conversationId: String? = null): Envelope.Text {
        val text = Envelope.Text(
            senderId = identity.peerId,
            messageId = messageId,
            sentAt = Clock.System.now().toEpochMilliseconds(),
            body = body,
            conversationId = conversationId,
        )
        return if (conversationId == null) text else AuthorSignature.sign(identity, text)
    }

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
        _connectedClients.value = clients.map { (id, client) ->
            // The peer id travels with the link. It used to stop here, and every screen then
            // had to work back from the address to the person through the contacts table --
            // which lags the link by a database write, and is wrong outright once the address
            // has rotated (defects #26, #27).
            ConnectedClient(identifier = id, name = client.name, peerId = client.gate.peerId)
        }
    }

    /** The link [peerId] is reachable on now, or `null` if no admitted client claims it. */
    private fun linkFor(peerId: String): String? =
        clients.entries.firstOrNull { it.value.gate.peerId == peerId }?.key

    /**
     * [linkFor], but willing to wait out a handshake.
     *
     * A client only becomes addressable when its profile is admitted, so a peer whose link is
     * still shaking hands cannot be named yet -- and failing instantly would turn the ordinary
     * "it just reconnected" case into a dead end. If any connected client is still unidentified
     * it may be the one we want, so wait as long as a handshake is allowed to take.
     */
    private suspend fun awaitLinkFor(peerId: String): String? {
        withContext(confined) { linkFor(peerId) }?.let { return it }
        if (withContext(confined) { clients.values.none { it.gate.peerId == null } }) return null
        return withTimeoutOrNull(HANDSHAKE_TIMEOUT_MILLIS) {
            connectedClients.mapNotNull { list -> list.firstOrNull { it.peerId == peerId }?.identifier }.first()
        }
    }

    /** Whether some client is connected but has not said who it is; see [awaitLinkFor]. */
    private suspend fun anyUnidentified(): Boolean =
        withContext(confined) { clients.values.any { it.gate.peerId == null } }

    /**
     * Forgets every link but [keep] that claims [peerId].
     *
     * A client that rotated its address arrives as a *new* entry, so another link claiming the
     * same peer is the one it just left. Without this the peer sits in the list twice and
     * [linkFor] can hand a send to the corpse. Android reports the old link gone promptly; iOS
     * learns only when notifications stop, so the overlap can last -- and the more clients a
     * server holds, the likelier it is that one of them is mid-rotation.
     */
    private fun dropStaleLinksFor(peerId: String, keep: String) {
        val stale = clients.filterKeys { it != keep }.filterValues { it.gate.peerId == peerId }.keys.toList()
        for (id in stale) {
            bleLog("Server", "$peerId is back on $keep; dropping its old link $id")
            linkMemory?.forget(id)
            codec.forget(id)
            clients.remove(id)
        }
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
