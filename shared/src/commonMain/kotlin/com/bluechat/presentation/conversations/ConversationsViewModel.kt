package com.bluechat.presentation.conversations

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.bluechat.domain.messaging.MessageIntake
import com.bluechat.domain.presence.PresenceTracker
import com.bluechat.domain.repository.BleController
import com.bluechat.domain.repository.BluetoothRadio
import com.bluechat.domain.repository.BlePeripheralServer
import com.bluechat.domain.repository.ConversationRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

class ConversationsViewModel(
    private val conversationRepository: ConversationRepository,
    server: BlePeripheralServer,
    presenceTracker: PresenceTracker,
    private val bleController: BleController,
    intake: MessageIntake,
    radio: BluetoothRadio,
) : ViewModel() {

    private val _state = MutableStateFlow(ConversationsUiState())

    /**
     * The newest problem from the parts that run whether or not their screen is open: message
     * intake first (a lost message is the worst of them), then the radio, then the server,
     * then the client. The radio's message is derived from its state, so it goes as soon as
     * Bluetooth is back; the server and client no longer report the radio themselves. A
     * dismissed error stays hidden until a different one turns up.
     */
    private val currentError = combine(
        intake.lastError,
        radio.state,
        server.lastError,
        bleController.lastError,
    ) { intakeError, radioState, serverError, clientError ->
        intakeError ?: radioState.problem ?: serverError ?: clientError
    }
    private val dismissedError = MutableStateFlow<String?>(null)
    private val error = combine(currentError, dismissedError) { current, dismissed ->
        current?.takeIf { it != dismissed }
    }

    init {
        // A dismissal silences the problem in front of you, not every future recurrence of it
        // (defect #20). Without this, dismissing "Bluetooth is off" once hid it for the life
        // of the ViewModel: the text is what identifies a dismissal, so the *same* message
        // after a full recovery stayed hidden too. Letting the dismissal lapse as soon as the
        // error clears keeps the comparison by text, which is what makes a *different* error
        // get through while the dismissed one is still current.
        viewModelScope.launch {
            currentError.collect { if (it == null) dismissedError.value = null }
        }
    }

    val state = combine(
        _state,
        conversationRepository.observeAll(),
        conversationRepository.observeTotalUnread(),
        server.connectedClients,
        combine(presenceTracker.observe(), error, ::Pair),
    ) { state, conversations, totalUnread, clients, (presence, errorMessage) ->
        state.copy(
            errorMessage = errorMessage,
            presence = presence,
            conversations = conversations,
            totalUnread = totalUnread,
            connectedClientTransportIds = clients.map { it.identifier }.toSet(),
            isLoaded = true,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), ConversationsUiState())

    /**
     * The screen is resumed (true) or paused (false). While visible, it holds the scan so
     * presence (B5) shows who is nearby now; paused, it releases it, so nothing scans in the
     * background on its behalf.
     */
    fun onVisibilityChanged(visible: Boolean) {
        bleController.setScanHold(SCAN_HOLDER, visible)
    }

    override fun onCleared() {
        // Only this screen's own hold. The controller itself is a singleton and stays alive.
        bleController.setScanHold(SCAN_HOLDER, false)
    }

    fun dismissError() {
        viewModelScope.launch { dismissedError.value = currentError.first() }
    }

    fun toggleShowArchived() {
        _state.update { it.copy(showArchived = !it.showArchived) }
    }

    fun togglePinned(conversationId: String, pinned: Boolean) {
        viewModelScope.launch { conversationRepository.setPinned(conversationId, pinned) }
    }

    fun toggleMuted(conversationId: String, muted: Boolean) {
        viewModelScope.launch { conversationRepository.setMuted(conversationId, muted) }
    }

    fun setArchived(conversationId: String, archived: Boolean) {
        viewModelScope.launch { conversationRepository.setArchived(conversationId, archived) }
    }

    /** Deletes the conversation and its history. The contact, if any, is kept. */
    fun delete(conversationId: String) {
        viewModelScope.launch { conversationRepository.delete(conversationId) }
    }

    private companion object {
        const val SCAN_HOLDER = PresenceTracker.SCAN_HOLDER_PREFIX + "conversations"
    }
}
