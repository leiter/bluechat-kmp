package com.bluechat.presentation.server

import com.bluechat.domain.messaging.MessageSender
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.bluechat.domain.messaging.IncomingMessageCoordinator
import com.bluechat.domain.repository.BlePeripheralServer
import com.bluechat.domain.repository.ChatRepository
import com.bluechat.presentation.chat.ChatUiState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class BroadcastChatViewModel(
    private val server: BlePeripheralServer,
    private val chatRepository: ChatRepository,
    private val sender: MessageSender,
) : ViewModel() {

    private val _uiState = MutableStateFlow(ChatUiState())

    val state = combine(
        _uiState,
        chatRepository.getMessagesForConversation(BROADCAST_DEVICE_ID),
    ) { ui, messages ->
        ui.copy(
            messages = messages,
            isConnected = true,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), ChatUiState())

    // Incoming messages are mirrored into this thread by IncomingMessageCoordinator, so this
    // screen only has to read them back out of the database.

    fun sendMessage(text: String) {
        if (text.isBlank()) return
        viewModelScope.launch { sender.broadcast(BROADCAST_DEVICE_ID, text) }
    }

    companion object {
        const val BROADCAST_DEVICE_ID = IncomingMessageCoordinator.BROADCAST_DEVICE_ID
    }
}
