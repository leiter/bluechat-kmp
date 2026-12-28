package com.bluechat.presentation.chat

import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.Flow
import com.bluechat.domain.repository.ConversationDirectory
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withTimeoutOrNull
import com.bluechat.data.ble.bleLog
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.bluechat.domain.model.BleDevice
import com.bluechat.domain.interaction.Choice
import com.bluechat.domain.interaction.InteractionSender
import com.bluechat.domain.interaction.InteractionStore
import com.bluechat.domain.interaction.Votes
import com.bluechat.domain.group.GroupLeaving
import com.bluechat.domain.identity.LocalIdentity
import com.bluechat.domain.model.ConnectionState
import com.bluechat.domain.model.Conversation
import com.bluechat.domain.model.ConversationKind
import com.bluechat.domain.model.PeerMessage
import com.bluechat.domain.messaging.MessageSender
import com.bluechat.domain.notification.ConversationVisibility
import com.bluechat.domain.repository.BleController
import com.bluechat.domain.repository.BlePeripheralServer
import com.bluechat.domain.repository.BluetoothRadio
import com.bluechat.domain.repository.ChatRepository
import com.bluechat.domain.repository.MessageQueueRepository
import com.bluechat.domain.repository.PeerDirectory
import com.bluechat.util.SignalStrength
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlin.time.Clock

/**
 * @param transportId how the peer is currently reachable (Bluetooth address / CoreBluetooth
 *   UUID). The conversation itself is keyed on the peer's stable identity, which is resolved
 *   from this and may only become known once the peer announces itself.
 * @param topicId a topic with this peer to show instead of the direct chat (M2). Its messages
 *   are sent with its id; the connection, outbox and read receipts are the peer's, as for the
 *   direct chat.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ChatViewModel(
    private val transportId: String,
    private val bleController: BleController,
    /** The peripheral role: this peer may be a client of ours rather than us of theirs. */
    private val server: BlePeripheralServer,
    private val chatRepository: ChatRepository,
    private val peerDirectory: PeerDirectory,
    /** Only for the outbox's count; [MessageSender] fills and drains it. */
    private val messageQueueRepository: MessageQueueRepository,
    private val conversationVisibility: ConversationVisibility,
    private val topicId: String? = null,
    private val conversationDirectory: ConversationDirectory? = null,
    /** While Bluetooth cannot be used, that is the error to show, in the radio's words. */
    radio: BluetoothRadio? = null,
    private val sender: MessageSender,
    /** M6 §7: the interaction log and the one place an event is sent. Null where votes are not offered. */
    private val interactions: InteractionStore? = null,
    private val interactionSender: InteractionSender? = null,
    private val identity: LocalIdentity? = null,
    /** M6: leaving a group. Null where the action is not offered. */
    private val groupLeaving: GroupLeaving? = null,
) : ViewModel() {

    private val error: Flow<String?> = radio?.state
        ?.combine(bleController.lastError) { radioState, error -> radioState.problem ?: error }
        ?: bleController.lastError

    private val _uiState = MutableStateFlow(ChatUiState())

    private var typingJob: Job? = null
    private var connectJob: Job? = null
    private var isCurrentlyTyping = false

    private val peer = ChatPeer(server, peerDirectory)

    /** Who this screen is about; see [ChatPeer] for why the route's argument will not do. */
    private val peerId: StateFlow<String> = peer.observe(transportId, viewModelScope)

    /** The direct chat's key, or the topic's id (M2). */
    private val conversationKey: Flow<String> = if (topicId != null) flowOf(topicId) else peerId

    /**
     * The address this conversation's peer is currently reached at; see [peerAddress].
     *
     * Observed, not read once: a peer's BLE address rotates, and after the controller follows
     * it to a new one (decision E2) the contact is rewritten. A snapshot taken when the screen
     * opened would then name an address nobody holds, and [linkIsOurs] would call this peer's
     * own link somebody else's -- showing Disconnected and queueing every message, with the
     * link right there.
     */
    private val peerAddressFlow: Flow<String> =
        peerDirectory.observeContact(transportId).map { it?.lastTransportId ?: transportId }

    /**
     * Whether the client's one link is *this* peer's.
     *
     * There is a single central link for the whole app, and nothing on this screen used to
     * check whose it was: a chat opened while another peer was connected showed that peer's
     * connection state, signal and typing, and `send` -- which takes no peer -- wrote this
     * chat's messages to that peer's link, filed under this conversation and shown as Sent.
     * Under F1 they were sealed to the wrong peer's key, so the wrong peer could read them
     * (found by reading the code, 2026-12-27).
     *
     * Unknown counts as ours: a null [BleController.connectedDeviceId] means there is no link,
     * and then the connection state says so anyway. Only a link we can see belongs to somebody
     * else is excluded.
     */
    private val linkIsOurs: Flow<Boolean> = combine(
        bleController.connectedDeviceId,
        peerAddressFlow,
    ) { connected, address -> connected == null || connected == address }

    /** A topic or group is called by its own name; the direct chat, after the peer. */
    private val title: Flow<String?> = peerId.flatMapLatest(peerDirectory::observeDisplayName)
        .combine(flow { emit(conversationTitle()) }) { peer, own -> own ?: peer }

    /**
     * What this conversation calls itself: a topic's or group's own name, and for a group that
     * was never named, the same words the chat list uses for one. Null for a direct chat, which
     * is named after the person.
     */
    private suspend fun conversationTitle(): String? {
        val info = conversationDirectory?.find(topicId ?: transportId) ?: return null
        return info.title
            ?: Conversation.BROADCAST_TITLE.takeIf { info.kind == ConversationKind.Group }
    }

    /** True while this peer is one of our clients: it reaches us, rather than us it. */
    private val isOurClient: Flow<Boolean> = combine(server.connectedClients, peerId) { clients, id ->
        clients.any { it.peerId == id }
    }

    /**
     * Which role last reached this peer, from its contact; null for one never reached.
     *
     * Recorded, not inferred from the live client list, which is right only while the peer is
     * connected -- and this screen exists precisely so that a client of ours that has stepped
     * away can still be opened and replied to (defect #19).
     */
    private val reachedAsServer: Flow<Boolean?> =
        peerId.flatMapLatest(peerDirectory::observeContact).map { it?.reachedAsServer }

    /**
     * Connected in **either** role, which is the whole point of one chat screen.
     *
     * A peer we dialled shows the central link's state, but only while that link is this
     * peer's ([linkIsOurs]). A peer that dialled us is connected exactly while the server
     * lists it, by identity -- comparing a remembered address instead said "Not connected"
     * about a client that was connected and listed under a rotated one (defect #27).
     */
    /** The connection as this screen sees it, and whether this screen is the one holding it. */
    /**
     * @param ours whether the link is ours to drop.
     * @param hasPeer whether there is one person behind this screen to dial at all. False only
     *   for a group we host, which is keyed on the group rather than on anybody.
     */
    private data class Link(val state: ConnectionState, val ours: Boolean, val hasPeer: Boolean = true)

    /**
     * For a group we host: whether any of its members is connected, which is as much as
     * "connected" can mean for a group -- there is no one link behind it.
     *
     * `null` for anything else, so the ordinary peer rules below decide. A member's group chat
     * is not this case: it runs on the host's own link, like any topic.
     */
    private val groupReach: Flow<ConnectionState?> = server.connectedClients.map { clients ->
        val group = hostedGroup() ?: return@map null
        val members = conversationDirectory?.find(group)?.members.orEmpty()
        if (clients.any { it.peerId in members }) ConnectionState.Connected else ConnectionState.Disconnected
    }

    private val peerReach: Flow<Link> = combine(
        bleController.connectionState,
        linkIsOurs,
        isOurClient,
        reachedAsServer,
    ) { state, ours, theirs, serverSide ->
        when {
            theirs -> Link(ConnectionState.Connected, ours = false)
            // A client of ours the server is not listing is away, whatever the central link
            // is doing: that link is somebody else's conversation entirely.
            serverSide == true -> Link(ConnectionState.Disconnected, ours = false)
            ours -> Link(state, ours = state == ConnectionState.Connected)
            else -> Link(ConnectionState.Disconnected, ours = false)
        }
    }

    /**
     * A group of ours answers for itself; everything else is one peer.
     *
     * Never ours to drop, and never ours to dial either: [Link.hasPeer] is false for a group
     * we host, which is what keeps a Connect button off a screen with nobody to connect to.
     */
    private val reachable: Flow<Link> = combine(groupReach, peerReach) { group, peer ->
        group?.let { Link(it, ours = false, hasPeer = false) } ?: peer
    }

    private val messages = conversationKey.flatMapLatest(chatRepository::getMessagesForConversation)

    /**
     * The votes in this conversation, folded from its events (M6 §7).
     *
     * Each card is placed at the moment its question was asked -- the author's clock -- so a
     * start that arrived late over a relay still lands where the conversation was at the time,
     * rather than at the bottom as though it had just been asked.
     */
    private val votes: Flow<List<ChatItem.Vote>> = conversationKey.flatMapLatest { key ->
        interactions?.observe(key)?.map { events ->
            Votes.allIn(events).mapNotNull { state ->
                val askedAt = events
                    .filter { it.interactionId == state.interactionId }
                    .minOfOrNull { it.sentAt }
                    ?: return@mapNotNull null
                ChatItem.Vote(state, askedAt)
            }
        } ?: flowOf(emptyList())
    }

    val state = combine(
        combine(
            _uiState,
            messages,
            title,
            reachable,
            error,
        ) { ui, msgs, peerName, link, error ->
            ui.copy(
                messages = msgs,
                deviceName = peerName,
                connectionState = link.state,
                canDisconnect = link.ours,
                canConnect = link.hasPeer,
                // A producer's error outranks ours; ours shows when there is none. `connect`
                // sets one when the attempt threw, and clears it when the next one starts.
                errorMessage = error ?: ui.errorMessage,
            )
        },
        conversationKey.flatMapLatest(messageQueueRepository::getPendingCount),
        bleController.reconnectAttempt,
        bleController.rssi.combine(linkIsOurs) { rssi, ours -> rssi.takeIf { ours } },
        peerId.flatMapLatest(peerDirectory::observePeerIdentity),
    ) { base, pendingCount, reconnectAttempt, rssi, peerIdentity ->
        base.copy(
            pendingMessageCount = pendingCount,
            reconnectAttempt = reconnectAttempt,
            signalStrength = SignalStrength.fromRssi(rssi),
            peerIdentity = peerIdentity,
        )
    }
        // Chained, not a sixth argument: `combine` is only typed to five flows, and an
        // `Array<Any?>` overload would give up every one of these types.
        .combine(votes) { base, votes ->
            base.copy(votes = votes, localPeerId = identity?.peerId)
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), ChatUiState())

    /** M6 §7: asks a question in this conversation. */
    fun startVote(question: String) {
        val sender = interactionSender ?: return
        viewModelScope.launch {
            runCatching { sender.startVote(conversationKey.first(), question) }
        }
    }

    /** M6 §7: answers one. Answering again replaces the earlier answer. */
    fun answerVote(interactionId: String, choice: Choice) {
        val sender = interactionSender ?: return
        viewModelScope.launch {
            runCatching { sender.answer(conversationKey.first(), interactionId, choice) }
        }
    }

    /** M6 §7: closes one we started; nobody else's close counts. */
    fun closeVote(interactionId: String) {
        val sender = interactionSender ?: return
        viewModelScope.launch {
            runCatching { sender.close(conversationKey.first(), interactionId) }
        }
    }

    init {
        // Whether this screen hosts a group, which decides whether the top bar offers adding
        // people to it (M4 §4.3). Looked up once: a group's host never changes.
        viewModelScope.launch {
            hostedGroup()?.let { id -> _uiState.value = _uiState.value.copy(hostedGroupId = id) }
        }

        // Whether this screen is a group we could leave (M6). Not the same question as hosting
        // it: a host may not leave, so the two are mutually exclusive by construction.
        viewModelScope.launch {
            val id = topicId ?: transportId
            val info = conversationDirectory?.find(id)
            if (info?.kind == ConversationKind.Group && info.ownerId != identity?.peerId) {
                val left = conversationDirectory.leftAt(id) != null
                _uiState.value = _uiState.value.copy(
                    leavableGroupId = id.takeUnless { left },
                    hasLeft = left,
                )
            }
        }

        // NOTE: this screen deliberately does NOT subscribe to inbound chat messages.
        // IncomingMessageCoordinator owns the only such subscription, for the whole process,
        // because a per-screen collector drops anything that arrives while the screen is
        // closed -- the message is then lost permanently.
        //
        // Typing is the exception: it is transient UI state that is only meaningful while
        // someone is looking at the conversation, so it never needs to be persisted.
        bleController.incomingMessages
            .filterIsInstance<PeerMessage.Typing>()
            // Somebody else's typing is not this peer's.
            .filter { linkIsOurs.first() }
            .onEach { typing ->
                _uiState.value = _uiState.value.copy(isRemoteTyping = typing.isTyping)
            }
            .launchIn(viewModelScope)

        // Drain on the *pair*, not on the connection alone. The key starts as the transport
        // address and becomes the peer id once the peer announces itself, while the outbox is
        // keyed on whatever the key was when the message was queued -- so a reply queued from a
        // notification is filed under the peer id, and a chat opened from the picker would drain
        // under the address, find nothing, and never try again: one `distinctUntilChanged` on
        // the connection state, and the link never transitions twice (device session
        // 2026-12-26). Draining again when the key resolves costs an empty lookup at worst.
        combine(
            bleController.connectionState.map { it == ConnectionState.Connected },
            linkIsOurs,
            conversationKey,
        ) { isConnected, ours, key -> key.takeIf { isConnected && ours } }
            .distinctUntilChanged()
            .onEach { key -> key?.let { sender.drainOutbox(it, topicId) } }
            .launchIn(viewModelScope)

        // Read receipts are sent from onVisibilityChanged, not here: this ViewModel outlives
        // the screen being visible (app in background), and "read" means on screen.
    }

    fun sendMessage(text: String) {
        if (text.isBlank()) return
        // Named by identity, and left to the sender to route: it reads the role off the
        // contact, so one screen serves a peer we dialled and a peer that dialled us. Without
        // the name the sender's own guard short-circuits and the message goes over whatever
        // link happens to be up -- see [linkIsOurs].
        viewModelScope.launch {
            // A group of our own has no one person behind it: the message goes to every member,
            // and is kept for those that are away (M4 §4.4). A group we only belong to is a
            // topic whose person is the host, which the branch below already handles.
            hostedGroup()?.let { group ->
                sender.sendToGroup(group, text)
                return@launch
            }
            val peer = peerNow()
            sender.sendToPeer(
                conversationId = topicId ?: peer,
                peerId = peer,
                text = text,
                topicId = topicId,
                peerAddress = peerAddress(),
                reachedAsServer = reachedAsServerNow(peer),
            )
        }
    }

    /**
     * The id of the group this screen hosts, or `null` when it is not one.
     *
     * A screen keyed on a group's own id can only be its host's: a member reaches a group
     * through the host, so its route names that person and carries the group as a topic
     * ([Routes.forConversation]).
     */
    private suspend fun hostedGroup(): String? = conversationDirectory
        ?.groupsWeHost()
        ?.firstOrNull { it.conversationId == transportId }
        ?.conversationId

    /**
     * The group this screen belongs to **as a member**, or null.
     *
     * Null for a group we host: the host is who counts, so there is nobody to tell. Its own
     * reading is recorded straight into its tally instead ([IncomingMessageCoordinator]).
     */
    private suspend fun memberGroup(): String? {
        val id = topicId ?: return null
        val info = conversationDirectory?.find(id) ?: return null
        return id.takeIf { info.kind == ConversationKind.Group }
    }

    /**
     * Tells the peer we have seen everything of theirs that is on screen.
     *
     * The receipt goes out through whichever role reaches this peer, named by identity for a
     * client of ours so the server can follow it to the link it is on now (defect #27).
     *
     * Marked read even when the receipt cannot go out, so the unread badge does not stick:
     * since #19 this screen opens for a peer that is not connected at all, which is the point
     * of it. A receipt lost that way leaves the peer's message at Sent instead of Read.
     */
    private suspend fun acknowledgeUnreadMessages() {
        val peer = peerNow()
        val conversationId = topicId ?: peer
        val serverSide = reachedAsServerNow(peer)
        // M4 §4.4 step 4: in a group the receipt goes to the **host**, named with the group,
        // and the host counts. The author may well not be connected -- in a group only the
        // host is -- so a receipt sent straight at it would usually reach nobody.
        val group = memberGroup()
        for (msg in chatRepository.getUnreadMessages(conversationId)) {
            if (msg.messageUuid.isBlank()) continue
            runCatching {
                if (serverSide) server.sendReadReceipt(peer, msg.messageUuid, group)
                else bleController.sendReadReceipt(msg.messageUuid, group)
            }
            chatRepository.markMessageAsRead(msg.id, Clock.System.now().toEpochMilliseconds())
        }
    }

    fun onTextChanged(text: String) {
        if (text.isNotBlank() && !isCurrentlyTyping) {
            setTyping(true)
        }
        typingJob?.cancel()
        typingJob = viewModelScope.launch {
            delay(TYPING_TIMEOUT_MILLIS)
            setTyping(false)
        }
    }

    private fun setTyping(isTyping: Boolean) {
        if (isCurrentlyTyping == isTyping) return
        isCurrentlyTyping = isTyping
        viewModelScope.launch { runCatching { bleController.sendTypingIndicator(isTyping) } }
    }

    private var visibilityJob: Job? = null

    /**
     * Called by the screen when it is resumed (true) or paused (false).
     *
     * While visible, this conversation raises no notifications and its existing one is
     * cleared (E4), and whatever the peer sent is acknowledged with read receipts: on open,
     * as new messages arrive, and when a connection comes up while the screen is showing.
     * Before C3 receipts went out whenever this ViewModel existed, including while the app
     * sat in the background on this chat.
     */
    fun onVisibilityChanged(visible: Boolean) {
        visibilityJob?.cancel()
        visibilityJob = if (visible) {
            viewModelScope.launch {
                conversationVisibility.track(conversationKey, this)
                // On what is on screen and on reachability, not on the *central* link: a peer
                // that dialled us has no link of ours, and gating on one meant the server role
                // never acknowledged anything. Reachability still re-triggers, so a receipt
                // that could not go out is retried when the peer comes back.
                combine(messages, reachable) { _, _ -> }
                    .onEach { acknowledgeUnreadMessages() }
                    .launchIn(this)
            }
        } else {
            null
        }
    }

    /**
     * Opens a link to this peer again, by hand.
     *
     * Two things have to happen first. The auto-reconnect is re-armed, because it gives up
     * after five attempts and stays given up: an outage longer than about two minutes
     * otherwise leaves the chat dead even after the peer is back (#17). And we **wait for the
     * peer to advertise** before connecting, rather than sleeping a fixed moment and hoping.
     *
     * [BleController.connect] fails outright with "Device is no longer in range" when it has
     * no advertisement for the address, and its cache is in memory, so it is empty after
     * every app start. A fixed 2 s window was a coin toss — the auto-reconnect gets away with
     * one only because it takes five of them. Here the scan is held until the peer actually
     * turns up, or [CONNECT_SCAN_TIMEOUT_MILLIS] passes.
     *
     * And it connects to [peerAddress], not to [transportId]: this screen's route argument is
     * the *conversation* id, which is the peer's stable id as soon as one is known, and only
     * an address when the chat was opened straight from the picker. Handing a peer id to the
     * controller matches no advertisement that will ever arrive.
     *
     * In [viewModelScope], like the picker's connect: the chat is on screen while it runs,
     * and a cancelled *connect* leaves nothing behind. Disconnecting is the one that must not
     * be cancelled with the screen ([disconnect]).
     */
    fun connect() {
        if (connectJob?.isActive == true) return
        connectJob = viewModelScope.launch {
            _uiState.update { it.copy(isConnecting = true, errorMessage = null) }
            bleController.clearError()
            bleController.enableAutoReconnect(true)
            bleController.setScanHold(SCAN_HOLDER, true)
            try {
                val address = peerAddress()
                val found = withTimeoutOrNull(CONNECT_SCAN_TIMEOUT_MILLIS) {
                    bleController.scannedDevices.first { devices ->
                        // A *fresh* sighting. The list is only pruned around a running scan, so
                        // a result left over from an earlier one used to satisfy this at once,
                        // and the wait that exists to find the peer returned having found a
                        // peer that had been gone for half an hour (device session 2026-12-26).
                        val cutoff = Clock.System.now().toEpochMilliseconds() - BleDevice.NEARBY_WINDOW_MILLIS
                        devices.any { it.identifier == address && it.lastSeenAt >= cutoff }
                    }
                }
                if (found == null) bleLog("Chat", "connect: $address never advertised, trying anyway")
                // Connect anyway when it never showed: the controller has the last word on
                // whether it can reach the address, and says so in its own words.
                // With the name as well as the address: the stored address is the one the peer
                // was *last* reached at, and a random address rotates whenever its radio
                // cycles, so after a restart the address alone can be dead with no way to tell
                // (device session 2026-12-26).
                bleController.connect(address, peerAdvertisedName())
            } catch (e: CancellationException) {
                // The screen closing cancels this job, and a cancelled connect must leave
                // nothing behind: never report that as a failure.
                throw e
            } catch (e: Exception) {
                // kable throws from its own handler, in *our* coroutine's context: with only a
                // `finally` here the exception left `viewModelScope.launch` and killed the
                // process (`NotConnectedException: Disconnect detected`, device session
                // 2026-12-26). The picker has always caught it; this path had not.
                bleLog("Chat", "connect failed: ${e::class.simpleName}: ${e.message}")
                _uiState.update { it.copy(errorMessage = e.message ?: "Could not connect.") }
            } finally {
                // Our own hold only; the controller is a singleton others scan through too.
                bleController.setScanHold(SCAN_HOLDER, false)
                _uiState.update { it.copy(isConnecting = false) }
            }
        }
    }

    /**
     * The Bluetooth address to dial for this conversation.
     *
     * [transportId] is the route argument, which is an address only when the chat was opened
     * from the picker; from the chat list it is the peer's stable id. The address the peer was
     * last reached at is recorded on its contact, so that is the one to use, falling back to
     * the route argument for a peer we have never exchanged profiles with.
     */
    /** This screen's peer, read now rather than awaited; see [ChatPeer.now]. */
    private suspend fun peerNow(): String = peer.now(transportId, peerId.value)

    /**
     * Whether a reply to [peer] has to go out through the peripheral role, decided once for
     * both the message and its read receipts.
     *
     * The recorded role first, then the live client list for a peer we have never reached --
     * which is the only case where guessing from it is not the mistake defect #19 was.
     */
    private suspend fun reachedAsServerNow(peer: String): Boolean =
        // A peer the server is listing right now is reachable that way, whatever the contact
        // remembers. Defect #19 was inferring the role from this list when the peer was
        // *absent* from it; reading it as a positive signal is not the same mistake.
        server.connectedClients.value.any { it.peerId == peer } ||
            peerDirectory.observeContact(peer).first()?.reachedAsServer == true

    private suspend fun peerAddress(): String {
        return peerDirectory.contactFor(peerNow())?.lastTransportId ?: transportId
    }

    /**
     * The name this peer advertises (M1), so the controller can find it again at whatever
     * address it has rotated to. Null for a peer we hold no contact for -- there is then
     * nothing to go on but the address we were given.
     */
    private suspend fun peerAdvertisedName(): String? =
        // Only a name somebody actually gave: `displayName` otherwise falls back to a truncated
        // peer id, which no peer advertises and which would be a fabricated identity to hunt by.
        peerDirectory.contactFor(peerNow())?.takeIf { it.isNamed }?.displayName

    fun disconnect() {
        if (isCurrentlyTyping) setTyping(false)
        typingJob?.cancel()
        // In the controller's own scope, not viewModelScope: leaving the chat clears this
        // ViewModel, and the disconnect must not be cancelled with it (#16).
        bleController.disconnectIntentionally()
    }

    /**
     * M6: leaves this group. The screen stays open on the history, with the composer gone --
     * closing it as well would make a mis-tap unrecoverable, and the messages are still ours.
     */
    fun leaveGroup() {
        val id = _uiState.value.leavableGroupId ?: return
        viewModelScope.launch {
            when (groupLeaving?.leave(id)) {
                is GroupLeaving.Outcome.Left ->
                    _uiState.value = _uiState.value.copy(leavableGroupId = null, hasLeft = true)
                // Both refusals leave the screen as it is. `HostCannotLeave` cannot be reached
                // from here -- `leavableGroupId` is null for a group we host -- and is handled
                // rather than ignored so that a future caller is not silently wrong.
                else -> Unit
            }
        }
    }

    override fun onCleared() {
        // Only this screen's own hold; leaving mid-connect must not leave a scan running.
        bleController.setScanHold(SCAN_HOLDER, false)
    }

    private companion object {
        const val TYPING_TIMEOUT_MILLIS = 3000L

        /**
         * How long to wait for the peer to advertise before connecting anyway. Long enough
         * for a slow advertising interval; short enough that the button does not look stuck.
         */
        const val CONNECT_SCAN_TIMEOUT_MILLIS = 12_000L
        const val SCAN_HOLDER = "chat-connect"
    }
}
