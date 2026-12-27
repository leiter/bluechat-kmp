package com.bluechat.presentation.server

import com.bluechat.domain.messaging.MessageSender
import com.bluechat.domain.model.ConnectionState
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import com.bluechat.domain.repository.ConversationDirectory
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.bluechat.domain.notification.ConversationVisibility
import com.bluechat.domain.repository.BlePeripheralServer
import com.bluechat.domain.repository.ChatRepository
import com.bluechat.domain.repository.PeerDirectory
import com.bluechat.presentation.chat.ChatUiState
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.runningFold
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.stateIn
import com.bluechat.presentation.chat.observePeerIdentity
import kotlinx.coroutines.launch
import kotlin.time.Clock

/**
 * @param transportId the client's Bluetooth address. As with [com.bluechat.presentation.chat.ChatViewModel],
 *   the conversation is keyed on the peer's stable identity once it announces itself.
 * @param topicId a topic with this client to show instead of the direct chat (M2).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ServerChatViewModel(
    private val transportId: String,
    private val server: BlePeripheralServer,
    private val chatRepository: ChatRepository,
    private val peerDirectory: PeerDirectory,
    private val conversationVisibility: ConversationVisibility,
    private val topicId: String? = null,
    private val conversationDirectory: ConversationDirectory? = null,
    private val sender: MessageSender,
) : ViewModel() {

    private val _uiState = MutableStateFlow(ChatUiState())

    /**
     * Who this screen is about, learned once and then kept.
     *
     * The route hands us an address, which is all the server screen knows about a client it
     * has never met. An address is not a peer: the client's rotates every radio cycle, and
     * when it did, this screen lost its conversation, its title and its connection state, and
     * filed what was typed under a dead address (defect #27).
     *
     * Two sources, in that order of authority. The connected client list carries each link's
     * identity now that the server publishes it, and it is current the instant the link is
     * admitted. The contacts table is the fallback for a client that is not connected at all,
     * and lags the link by a database write. Once either has answered, the answer sticks --
     * neither can find a peer by an address it has already left, so letting the id go would
     * put us straight back where we started.
     */
    private val peerId: StateFlow<String> = combine(
        server.connectedClients,
        peerDirectory.observeContact(transportId),
    ) { clients, contact ->
        clients.firstOrNull { it.identifier == transportId }?.peerId ?: contact?.contactId
    }
        .runningFold(transportId) { known, found -> found ?: known }
        .distinctUntilChanged()
        // Hot, and started with the screen: `first()` on a cold `runningFold` hands back its
        // seed -- the route's address -- so every send and every receipt went out addressed
        // to the link again instead of the peer.
        .stateIn(viewModelScope, SharingStarted.Eagerly, transportId)

    /** The direct chat's key, or the topic's id (M2). A direct chat is keyed on its peer. */
    private val conversationKey: Flow<String> = if (topicId != null) flowOf(topicId) else peerId

    /** A topic is called by its own name; the direct chat, after the client. */
    private val title: Flow<String?> = peerId.flatMapLatest(peerDirectory::observeDisplayName)
        .combine(flow { emit(topicId?.let { conversationDirectory?.find(it)?.title }) }) { peer, topic ->
            topic ?: peer
        }

    /**
     * Whether this screen's peer is one of the clients connected right now.
     *
     * By identity. Comparing the route's address to [ConnectedClient.identifier] said
     * "Not connected" about a client that was connected and listed, under a new address
     * (defect #27), and says nothing at all about *which* client a link belongs to.
     */
    private val isConnected: Flow<Boolean> = combine(server.connectedClients, peerId) { clients, id ->
        clients.any { it.peerId == id }
    }

    val state = combine(
        _uiState,
        conversationKey.flatMapLatest(chatRepository::getMessagesForConversation),
        title,
        isConnected,
        peerId.flatMapLatest(peerDirectory::observePeerIdentity),
    ) { ui, messages, peerName, connected, peerIdentity ->
        ui.copy(
            messages = messages,
            deviceName = peerName,
            peerIdentity = peerIdentity,
            // Read from the live client list rather than hardcoded true. Since #19 the chat
            // list opens this screen for a client of ours whether or not it is connected --
            // that is the point, because no other screen can reply to one -- so the indicator
            // has to be able to say "away". [sendMessage] then records a Failed message, which
            // is honest, instead of the client screen's Queued, which here would be a promise
            // nothing can keep.
            //
            // `connectionState`, because that is what the top bar reads. This used to set a
            // separate `isConnected` that nothing displayed, so the screen claimed "Connected"
            // for a client that had walked away, and its tests passed on the unread field
            // (device session 2026-12-26).
            connectionState = if (connected) ConnectionState.Connected else ConnectionState.Disconnected,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), ChatUiState())

    // Incoming messages are persisted by IncomingMessageCoordinator for the whole process,
    // so this screen only has to read them back out of the database.

    fun sendMessage(text: String) {
        if (text.isBlank()) return
        // Named by identity, resolved by the server to whichever link the peer is on now.
        viewModelScope.launch {
            val peer = peerNow()
            sender.sendAsServer(topicId ?: peer, peer, text, topicId)
        }
    }

    /**
     * This screen's peer, read now rather than awaited.
     *
     * [peerId] is what the UI watches, but a flow is the wrong tool for a send: a message
     * typed the instant the screen opens would be addressed from whatever the flow had
     * emitted so far, which is the route's address. Both sources here answer immediately --
     * the client list is a [StateFlow], the contact a one-shot read -- and [peerId] is the
     * fallback, because after an address has rotated it is the only one that still knows who
     * this conversation is with.
     */
    private suspend fun peerNow(): String =
        server.connectedClients.value.firstOrNull { it.identifier == transportId }?.peerId
            ?: peerDirectory.contactFor(transportId)?.contactId
            ?: peerId.value

    private var visibilityJob: Job? = null

    /**
     * Called by the screen when it is resumed (true) or paused (false).
     *
     * While visible: no notifications for this conversation (E4), and everything the client
     * sent that is on screen is marked read and acknowledged with a read receipt (C3), both
     * when the screen opens and as new messages arrive. Paused, nothing is acknowledged:
     * "read" means someone actually had it on screen.
     */
    fun onVisibilityChanged(visible: Boolean) {
        visibilityJob?.cancel()
        visibilityJob = if (visible) {
            viewModelScope.launch {
                conversationVisibility.track(conversationKey, this)
                conversationKey
                    .flatMapLatest(chatRepository::getMessagesForConversation)
                    .onEach { acknowledgeUnread() }
                    .launchIn(this)
            }
        } else {
            null
        }
    }

    /**
     * Marks every unread inbound message read and sends the client a receipt for each.
     *
     * Marked read even when the receipt cannot go out (client gone), so the unread badge
     * does not stick -- which since #19 is the ordinary case, as this screen opens for a client
     * of ours whether or not it is connected. A receipt lost that way leaves the client's
     * message at Sent instead of Read.
     */
    private suspend fun acknowledgeUnread() {
        val peer = peerNow()
        val conversationId = topicId ?: peer
        for (message in chatRepository.getUnreadMessages(conversationId)) {
            if (message.messageUuid.isNotBlank()) {
                runCatching { server.sendReadReceipt(peer, message.messageUuid) }
            }
            chatRepository.markMessageAsRead(message.id, Clock.System.now().toEpochMilliseconds())
        }
    }
}
