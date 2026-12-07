package com.bluechat.presentation.chat

import com.bluechat.domain.model.ChatMessage
import com.bluechat.domain.model.ConnectionState
import com.bluechat.util.SignalStrength

data class ChatUiState(
    val messages: List<ChatMessage> = emptyList(),
    val isConnected: Boolean = true,
    val deviceName: String? = null,
    val connectionState: ConnectionState = ConnectionState.Connected,
    val errorMessage: String? = null,
    val pendingMessageCount: Int = 0,
    val isRemoteTyping: Boolean = false,
    val reconnectAttempt: Int = 0,
    val signalStrength: SignalStrength = SignalStrength.None,
    /** A manual Connect is running: the offline notice says so instead of inviting another tap. */
    val isConnecting: Boolean = false,
    /** M3: verified or not, beside the connection status; `null` for the group chat or an unknown peer. */
    val peerIdentity: PeerIdentity? = null,
)
