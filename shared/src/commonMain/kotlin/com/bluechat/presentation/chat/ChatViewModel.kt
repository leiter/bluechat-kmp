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
import com.bluechat.domain.model.ChatMessage
import com.bluechat.domain.model.ConnectionState
import com.bluechat.domain.model.DeliveryStatus
import com.bluechat.domain.model.PeerMessage
import com.bluechat.domain.notification.ConversationVisibility
import com.bluechat.domain.repository.BleController
import com.bluechat.domain.repository.BluetoothRadio
import com.bluechat.domain.repository.ChatRepository
import com.bluechat.domain.repository.MessageQueueRepository
import com.bluechat.domain.repository.PeerDirectory
import com.bluechat.util.SignalStrength
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlin.time.Clock
import kotlin.uuid.Uuid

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
    private val chatRepository: ChatRepository,
    private val peerDirectory: PeerDirectory,
    private val messageQueueRepository: MessageQueueRepository,
    private val conversationVisibility: ConversationVisibility,
    private val topicId: String? = null,
    private val conversationDirectory: ConversationDirectory? = null,
    /** While Bluetooth cannot be used, that is the error to show, in the radio's words. */
    radio: BluetoothRadio? = null,
) : ViewModel() {

    private val error: Flow<String?> = radio?.state
        ?.combine(bleController.lastError) { radioState, error -> radioState.problem ?: error }
        ?: bleController.lastError

    private val _uiState = MutableStateFlow(ChatUiState())

    private var typingJob: Job? = null
    private var connectJob: Job? = null
    private var isCurrentlyTyping = false

    /** Starts as the transport address and switches to the peer id once it is announced. */
    private val peerKey = peerDirectory.observeConversationKey(transportId)

    /** The direct chat's key, or the topic's id (M2). */
    private val conversationKey: Flow<String> = if (topicId != null) flowOf(topicId) else peerKey

    /** A topic is called by its own name; the direct chat, after the peer. */
    private val title: Flow<String?> = peerDirectory.observeDisplayName(transportId)
        .combine(flow { emit(topicId?.let { conversationDirectory?.find(it)?.title }) }) { peer, topic ->
            topic ?: peer
        }

    private val messages = conversationKey.flatMapLatest(chatRepository::getMessagesForConversation)

    val state = combine(
        combine(
            _uiState,
            messages,
            title,
            bleController.connectionState,
            error,
        ) { ui, msgs, peerName, connState, error ->
            ui.copy(
                messages = msgs,
                deviceName = peerName,
                isConnected = connState == ConnectionState.Connected,
                connectionState = connState,
                errorMessage = error,
            )
        },
        conversationKey.flatMapLatest(messageQueueRepository::getPendingCount),
        bleController.reconnectAttempt,
        bleController.rssi,
        peerDirectory.observePeerIdentity(transportId),
    ) { base, pendingCount, reconnectAttempt, rssi, peerIdentity ->
        base.copy(
            pendingMessageCount = pendingCount,
            reconnectAttempt = reconnectAttempt,
            signalStrength = SignalStrength.fromRssi(rssi),
            peerIdentity = peerIdentity,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), ChatUiState())

    init {
        // NOTE: this screen deliberately does NOT subscribe to inbound chat messages.
        // IncomingMessageCoordinator owns the only such subscription, for the whole process,
        // because a per-screen collector drops anything that arrives while the screen is
        // closed -- the message is then lost permanently.
        //
        // Typing is the exception: it is transient UI state that is only meaningful while
        // someone is looking at the conversation, so it never needs to be persisted.
        bleController.incomingMessages
            .filterIsInstance<PeerMessage.Typing>()
            .onEach { typing ->
                _uiState.value = _uiState.value.copy(isRemoteTyping = typing.isTyping)
            }
            .launchIn(viewModelScope)

        bleController.connectionState
            .map { it == ConnectionState.Connected }
            .distinctUntilChanged()
            .onEach { isConnected ->
                if (isConnected) sendQueuedMessages()
            }
            .launchIn(viewModelScope)

        // Read receipts are sent from onVisibilityChanged, not here: this ViewModel outlives
        // the screen being visible (app in background), and "read" means on screen.
    }

    fun sendMessage(text: String) {
        if (text.isBlank()) return
        viewModelScope.launch {
            // The same id goes on the wire, so the peer can de-duplicate a re-delivery and
            // acknowledge this exact message with a read receipt.
            val messageId = Uuid.random().toString()
            val conversationId = conversationKey.first()
            val connected = bleController.connectionState.value == ConnectionState.Connected

            val message = ChatMessage(
                conversationId = conversationId,
                message = text,
                isFromLocalUser = true,
                timestamp = Clock.System.now().toEpochMilliseconds(),
                deliveryStatus = if (connected) DeliveryStatus.Sending else DeliveryStatus.Queued,
                messageUuid = messageId,
            )
            val id = chatRepository.insertMessage(message)

            if (!connected) {
                messageQueueRepository.queueMessage(conversationId, "$id:$messageId:$text")
                return@launch
            }

            try {
                bleController.send(messageId, text, topicId)
                chatRepository.updateMessageStatus(id, DeliveryStatus.Sent)
            } catch (_: Exception) {
                chatRepository.updateMessageStatus(id, DeliveryStatus.Failed)
            }
        }
    }

    /** Drains the outbox. Queue entries are `"chatMessageId:messageUuid:text"`. */
    private suspend fun sendQueuedMessages() {
        val conversationId = conversationKey.first()
        for (pending in messageQueueRepository.getMessagesToSend(conversationId)) {
            val parts = pending.message.split(":", limit = 3)
            val chatMessageId = parts.getOrNull(0)?.toLongOrNull()
            val messageId = parts.getOrNull(1)?.takeIf { it.isNotBlank() }
                ?: Uuid.random().toString()
            val body = parts.getOrNull(2) ?: pending.message

            try {
                chatMessageId?.let { chatRepository.updateMessageStatus(it, DeliveryStatus.Sending) }
                bleController.send(messageId, body, topicId)
                chatMessageId?.let { chatRepository.updateMessageStatus(it, DeliveryStatus.Sent) }
                messageQueueRepository.removeMessage(pending.id)
            } catch (_: Exception) {
                messageQueueRepository.incrementRetryCount(pending.id)
                chatMessageId?.let { chatRepository.updateMessageStatus(it, DeliveryStatus.Failed) }
            }
        }
    }

    /** Tells the peer we have seen everything of theirs that is on screen. */
    private suspend fun acknowledgeUnreadMessages() {
        val conversationId = conversationKey.first()
        for (msg in chatRepository.getUnreadMessages(conversationId)) {
            if (msg.messageUuid.isBlank()) continue
            runCatching {
                bleController.sendReadReceipt(msg.messageUuid)
                chatRepository.markMessageAsRead(
                    msg.id,
                    Clock.System.now().toEpochMilliseconds(),
                )
            }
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
                combine(messages, bleController.connectionState) { _, state -> state }
                    .onEach { state ->
                        if (state == ConnectionState.Connected) acknowledgeUnreadMessages()
                    }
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
            _uiState.update { it.copy(isConnecting = true) }
            bleController.clearError()
            bleController.enableAutoReconnect(true)
            bleController.setScanHold(SCAN_HOLDER, true)
            try {
                val address = peerAddress()
                val found = withTimeoutOrNull(CONNECT_SCAN_TIMEOUT_MILLIS) {
                    bleController.scannedDevices.first { devices ->
                        devices.any { it.identifier == address }
                    }
                }
                if (found == null) bleLog("Chat", "connect: $address never advertised, trying anyway")
                // Connect anyway when it never showed: the controller has the last word on
                // whether it can reach the address, and says so in its own words.
                bleController.connect(address)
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
    private suspend fun peerAddress(): String {
        val key = peerKey.first()
        return peerDirectory.contactFor(key)?.lastTransportId ?: transportId
    }

    fun disconnect() {
        if (isCurrentlyTyping) setTyping(false)
        typingJob?.cancel()
        // In the controller's own scope, not viewModelScope: leaving the chat clears this
        // ViewModel, and the disconnect must not be cancelled with it (#16).
        bleController.disconnectIntentionally()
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
