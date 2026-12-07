package com.bluechat.presentation.conversations

import com.bluechat.domain.model.Conversation
import com.bluechat.domain.presence.Presence

data class ConversationsUiState(
    val conversations: List<Conversation> = emptyList(),
    /**
     * Transport addresses currently connected to our GATT server.
     *
     * A conversation whose peer is in here is one *they* dialled, so replying has to go out
     * through the peripheral role. Everything else uses the central role. The roles are
     * distinct by decision (E3), so the chat list has to choose, and it cannot tell from the
     * conversation id alone.
     */
    val connectedClientTransportIds: Set<String> = emptySet(),
    val totalUnread: Int = 0,
    /** B5: presence per contact id. Absent means [Presence.NotNearby]. */
    val presence: Map<String, Presence> = emptyMap(),
    val showArchived: Boolean = false,
    /**
     * A problem the user should know about although no screen of its own is open: message
     * intake, the server or the client failed. Null when there is none, or it was dismissed.
     */
    val errorMessage: String? = null,
    /** True only once the first database read has arrived, so "empty" is not shown while loading. */
    val isLoaded: Boolean = false,
) {
    val archivedCount: Int get() = conversations.count { it.isArchived }

    /** What the list shows: the archive, or everything else. */
    val visibleConversations: List<Conversation>
        get() = conversations.filter { it.isArchived == showArchived }

    val isEmpty: Boolean get() = isLoaded && visibleConversations.isEmpty()

    /**
     * Whether the other side of [conversation] is reachable right now.
     *
     * The group thread counts as connected while any client is connected to our server,
     * since that is who a group message reaches.
     */
    fun presenceOf(conversation: Conversation): Presence = when {
        conversation.isGroup ->
            if (connectedClientTransportIds.isNotEmpty()) Presence.Connected else Presence.NotNearby
        // A topic's presence is its person's (M2).
        else -> presence[conversation.peerId ?: conversation.conversationId] ?: Presence.NotNearby
    }

    /**
     * True when this conversation must be opened on the server's chat screen, not the client's.
     *
     * Decided by the role the peer was last reached in, which is recorded on the contact. Only
     * a peer we have never completed a connection with has no role yet, and for that one the
     * live client list is still the best guess available.
     *
     * This used to be the live list alone. That is right while the peer is connected and wrong
     * the rest of the time: a client of ours that had merely stepped away opened the
     * central-role screen, which has no link to it and never will, so every reply typed there
     * was queued for a drain that could not come (defect #19).
     */
    fun isServerSide(conversation: Conversation): Boolean {
        val transportId = conversation.peerTransportId ?: return false
        return conversation.peerReachedAsServer ?: (transportId in connectedClientTransportIds)
    }
}
