package com.bluechat.presentation.chat

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.bluechat.domain.model.ConnectionState
import com.bluechat.presentation.components.BannerTone
import com.bluechat.presentation.components.StatusBanner

/**
 * A conversation: [ChatTopBar] (who, and whether they are connected), [MessageList] and
 * [MessageComposer]. Shared by the client's chat, the server's per-client chats and the group
 * chat; they differ only in what leaving means ([leavesConnection]) and in [fallbackTitle].
 */
@Composable
fun ChatScreen(
    state: ChatUiState,
    onSendMessage: (String) -> Unit,
    onLeave: () -> Unit,
    onTextChanged: (String) -> Unit = {},
    /**
     * Opens a link to the peer again. Null where there is no link to open (the server's own
     * chats): the offline notice is then never shown.
     */
    onConnect: (() -> Unit)? = null,
    /** Plain back, without dropping anything. Defaults to [onLeave] for the server's chats. */
    onBack: (() -> Unit)? = null,
    /**
     * True where leaving drops the link (a client chat): the top bar then says "Disconnect".
     * False for the server's chats, whose clients stay connected: a plain back arrow.
     */
    leavesConnection: Boolean = true,
    /** The title when the state has no peer name, e.g. "Group chat". */
    fallbackTitle: String = "Chat",
    modifier: Modifier = Modifier,
) {
    Scaffold(
        topBar = {
            ChatTopBar(
                title = state.deviceName?.takeIf { it.isNotBlank() } ?: fallbackTitle,
                connectionState = state.connectionState,
                signalStrength = state.signalStrength,
                // Only while there is something of ours to drop: see ChatTopBar.
                canDisconnect = leavesConnection && state.connectionState != ConnectionState.Disconnected,
                onDisconnect = onLeave,
                onBack = onBack ?: onLeave,
                peerIdentity = state.peerIdentity,
            )
        },
        modifier = modifier,
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                // Resize around the keyboard instead of letting the window pan: panning
                // pushed the top bar and the whole message list off-screen.
                .imePadding(),
        ) {
            if (state.connectionState == ConnectionState.Reconnecting && state.reconnectAttempt > 0) {
                StatusBanner(
                    message = "Reconnecting… (attempt ${state.reconnectAttempt} of $MAX_RECONNECT_ATTEMPTS)",
                    tone = BannerTone.Warning,
                    busy = true,
                )
            }

            MessageList(
                messages = state.messages,
                peerName = state.deviceName,
                isRemoteTyping = state.isRemoteTyping,
                modifier = Modifier.weight(1f),
            )

            state.errorMessage?.let { StatusBanner(message = it, tone = BannerTone.Error) }

            if (onConnect != null && state.connectionState == ConnectionState.Disconnected) {
                OfflineNotice(
                    pendingMessageCount = state.pendingMessageCount,
                    isConnecting = state.isConnecting,
                    onConnect = onConnect,
                )
            }

            MessageComposer(onSend = onSendMessage, onTextChanged = onTextChanged)
        }
    }
}

/** Matches the controller's limit; only used to say "attempt 2 of 5". */
private const val MAX_RECONNECT_ATTEMPTS = 5
