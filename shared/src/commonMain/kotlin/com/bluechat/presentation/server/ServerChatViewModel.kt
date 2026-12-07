package com.bluechat.presentation.server

import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.Flow
import com.bluechat.domain.repository.ConversationDirectory
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.bluechat.domain.model.ChatMessage
import com.bluechat.domain.model.DeliveryStatus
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
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.stateIn
import com.bluechat.presentation.chat.observePeerIdentity
import kotlinx.coroutines.launch
import kotlin.time.Clock
import kotlin.uuid.Uuid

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
) : ViewModel() {

    private val _uiState = MutableStateFlow(ChatUiState())

    /** The direct chat's key, or the topic's id (M2). */
    private val conversationKey: Flow<String> =
        if (topicId != null) flowOf(topicId) else peerDirectory.observeConversationKey(transportId)

    /** A topic is called by its own name; the direct chat, after the client. */
    private val title: Flow<String?> = peerDirectory.observeDisplayName(transportId)
        .combine(flow { emit(topicId?.let { conversationDirectory?.find(it)?.title }) }) { peer, topic ->
            topic ?: peer
        }

    val state = combine(
        _uiState,
        conversationKey.flatMapLatest(chatRepository::getMessagesForConversation),
        title,
        server.connectedClients,
        peerDirectory.observePeerIdentity(transportId),
    ) { ui, messages, peerName, clients, peerIdentity ->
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
            isConnected = clients.any { it.identifier == transportId },
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), ChatUiState())

    // Incoming messages are persisted by IncomingMessageCoordinator for the whole process,
    // so this screen only has to read them back out of the database.

    fun sendMessage(text: String) {
        if (text.isBlank()) return
        viewModelScope.launch {
            val messageId = Uuid.random().toString()
            val message = ChatMessage(
                conversationId = conversationKey.first(),
                message = text,
                isFromLocalUser = true,
                timestamp = Clock.System.now().toEpochMilliseconds(),
                deliveryStatus = DeliveryStatus.Sending,
                // Must match the id put on the wire, or the peer's read receipt has no row
                // to update and is silently dropped.
                messageUuid = messageId,
            )
            val id = chatRepository.insertMessage(message)
            try {
                server.sendTo(transportId, messageId, text, topicId)
                chatRepository.updateMessageStatus(id, DeliveryStatus.Sent)
            } catch (_: Exception) {
                chatRepository.updateMessageStatus(id, DeliveryStatus.Failed)
            }
        }
    }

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
        val conversationId = conversationKey.first()
        for (message in chatRepository.getUnreadMessages(conversationId)) {
            if (message.messageUuid.isNotBlank()) {
                runCatching { server.sendReadReceipt(transportId, message.messageUuid) }
            }
            chatRepository.markMessageAsRead(message.id, Clock.System.now().toEpochMilliseconds())
        }
    }
}
