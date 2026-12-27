package com.bluechat.presentation.chat

import com.bluechat.domain.model.ChatMessage
import com.bluechat.domain.model.ConnectionState
import com.bluechat.util.SignalStrength

data class ChatUiState(
    val messages: List<ChatMessage> = emptyList(),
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
    /**
     * Whether leaving this chat can drop a link, which is the only case the top bar offers
     * Disconnect in.
     *
     * False unless *we* hold the link: a peer that dialled us owns its own, and the group
     * chat has none. Offering it there would drop whatever the central happened to be
     * connected to -- somebody else's conversation entirely (M4).
     */
    val canDisconnect: Boolean = false,
)
