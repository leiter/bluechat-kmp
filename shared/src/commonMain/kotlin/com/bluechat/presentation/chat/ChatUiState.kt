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
    /**
     * Whether there is a peer here to dial, which is the only case the offline notice offers
     * Connect in.
     *
     * False for a group we host (M4): a host dials nobody, and the screen is keyed on the
     * group rather than on a person, so Connect could only try the group's id as an address
     * and fail with "Device is no longer in range". A member's group chat *is* a person -- the
     * host -- so it keeps the button.
     */
    val canConnect: Boolean = true,
    /**
     * The group this screen **hosts**, when it hosts one, so the top bar can offer adding
     * people to it (M4 §4.3).
     *
     * Null for everything else, which is what keeps the action off a screen that cannot use
     * it: only the owner of a conversation changes it, and as a member this screen is reached
     * through the host and has no say in who else is in.
     */
    val hostedGroupId: String? = null,
    /**
     * M6: a group we are a member of and could leave, or null. Null for a group we *host*,
     * because a host may not leave its own group (`GroupLeaving.Outcome.HostCannotLeave`), and
     * null once we have left, because leaving twice is not a thing.
     */
    val leavableGroupId: String? = null,
    /** M6: set once we have left this group. The history stays; what goes is the composer. */
    val hasLeft: Boolean = false,
    /** M6 §7: the votes in this conversation, each at the moment its question was asked. */
    val votes: List<ChatItem.Vote> = emptyList(),
    /** Who we are, so a vote card can show which way this phone went. */
    val localPeerId: String? = null,
) {
    /**
     * The history as one list: messages and vote cards in the order they belong, which is what
     * the list draws and what the day separators split on.
     *
     * Derived here rather than in the ViewModel so it is a pure function of the state, and
     * derived rather than stored so a vote whose events are still arriving cannot go stale.
     */
    val items: List<ChatItem>
        get() = (messages.map(ChatItem::Message) + votes).sortedBy { it.at }
}
