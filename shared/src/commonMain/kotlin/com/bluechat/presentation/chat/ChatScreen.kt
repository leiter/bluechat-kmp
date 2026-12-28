package com.bluechat.presentation.chat

import com.bluechat.domain.interaction.Choice
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.bluechat.domain.model.ConnectionState
import com.bluechat.domain.repository.BleController
import com.bluechat.presentation.components.BannerTone
import com.bluechat.presentation.components.StatusBanner

/**
 * A conversation: [ChatTopBar] (who, and whether they are connected), [MessageList] and
 * [MessageComposer]. Shared by the client's chat, the server's per-client chats and the group
 * chat; whether leaving can drop a link is [ChatUiState.canDisconnect], and the group
 * chat differs only in [fallbackTitle].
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
    /**
     * M4 §4.3: opens the picker for adding people to this group, by its id. Called only where
     * the state says this phone hosts one, so the caller may always pass it.
     */
    onAddMembers: ((String) -> Unit)? = null,
    /** M6 §7: asks a yes/no question here. Null where votes cannot be started. */
    onStartVote: ((String) -> Unit)? = null,
    /** M6: leaves this group. Null unless it is a group we are a member of. */
    onLeaveGroup: (() -> Unit)? = null,
    /** M6 §7: answers a vote in this conversation. */
    onAnswerVote: ((String, Choice) -> Unit)? = null,
    /** M6 §7: closes one we started. */
    onCloseVote: ((String) -> Unit)? = null,
    /** The title when the state has no peer name, e.g. "Group chat". */
    fallbackTitle: String = "Chat",
    modifier: Modifier = Modifier,
) {
    var leaving by rememberSaveable { mutableStateOf(false) }
    if (leaving && onLeaveGroup != null) {
        LeaveGroupDialog(
            groupTitle = state.deviceName,
            onLeave = { leaving = false; onLeaveGroup() },
            onDismiss = { leaving = false },
        )
    }

    var asking by rememberSaveable { mutableStateOf(false) }
    if (asking && onStartVote != null) {
        AskVoteDialog(
            onAsk = { question ->
                asking = false
                onStartVote(question)
            },
            onDismiss = { asking = false },
        )
    }

    Scaffold(
        topBar = {
            ChatTopBar(
                title = state.deviceName?.takeIf { it.isNotBlank() } ?: fallbackTitle,
                connectionState = state.connectionState,
                signalStrength = state.signalStrength,
                // Only while there is something of ours to drop: see ChatTopBar.
                // From the state, not the caller: only the screen's own ViewModel knows
                // whether the link on screen is one of ours to drop (M4).
                canDisconnect = state.canDisconnect,
                onDisconnect = onLeave,
                onBack = onBack ?: onLeave,
                peerIdentity = state.peerIdentity,
                // Both or neither: a screen that hosts no group, or a caller with no handler,
                // shows no action.
                onStartVote = onStartVote?.let { { asking = true } },
                onLeaveGroup = state.leavableGroupId?.let { onLeaveGroup?.let { { leaving = true } } },
                onAddMembers = state.hostedGroupId?.let { id ->
                    onAddMembers?.let { open -> { open(id) } }
                },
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
                    message = "Reconnecting… (attempt ${state.reconnectAttempt} of ${BleController.MAX_RECONNECT_ATTEMPTS})",
                    tone = BannerTone.Warning,
                    busy = true,
                )
            }

            MessageList(
                items = state.items,
                peerName = state.deviceName,
                isRemoteTyping = state.isRemoteTyping,
                onAnswer = onAnswerVote,
                onCloseVote = onCloseVote,
                localPeerId = state.localPeerId,
                modifier = Modifier.weight(1f),
            )

            state.errorMessage?.let { StatusBanner(message = it, tone = BannerTone.Error) }

            if (onConnect != null && state.canConnect && state.connectionState == ConnectionState.Disconnected) {
                OfflineNotice(
                    pendingMessageCount = state.pendingMessageCount,
                    isConnecting = state.isConnecting,
                    onConnect = onConnect,
                )
            }

            // M6: once we have left, the history stays and the composer goes. A disabled
            // composer would be worse -- it invites typing into something that cannot be sent.
            if (state.hasLeft) {
                LeftGroupNotice()
            } else {
                MessageComposer(onSend = onSendMessage, onTextChanged = onTextChanged)
            }
        }
    }
}

