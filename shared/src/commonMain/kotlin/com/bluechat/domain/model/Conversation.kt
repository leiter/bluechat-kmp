package com.bluechat.domain.model

/**
 * One row of the chat list.
 *
 * [lastMessageAt], [preview] and [unreadCount] are computed from the messages on every read
 * rather than stored, so this can never disagree with the history it summarises.
 */
data class Conversation(
    val conversationId: String,
    val title: String,
    val lastMessageAt: Long,
    val preview: String?,
    val previewIsFromLocalUser: Boolean,
    val unreadCount: Int,
    val isGroup: Boolean,
    /**
     * M4: a group's host. `null` for a direct chat, a topic, and the pre-M4 broadcast thread,
     * which has no membership and no host of record.
     */
    val hostId: String? = null,
    val isKnownContact: Boolean,
    /**
     * Where this peer was last reachable, or `null` for the group thread / an unknown peer.
     *
     * Carried so the chat list can tell which BLE role owns the conversation. The roles are
     * asymmetric by decision (E3), and a conversation with a client of our GATT server has to
     * open the server's chat screen -- opening the client one would try to reply down a
     * central-role connection that does not exist.
     */
    val peerTransportId: String?,
    /**
     * Which BLE role [peerTransportId] was last reached in: `true` when this peer dialled our
     * GATT server, so a reply must go out through the peripheral role.
     *
     * `null` until a connection with this peer has completed. It is recorded rather than
     * inferred from whoever is connected right now, because that inference opened the
     * central-role screen -- which can never reply to a client of ours -- every time the peer
     * happened to be away (defect #19).
     */
    val peerReachedAsServer: Boolean?,
    val isBlocked: Boolean,
    val isPinned: Boolean,
    val isMuted: Boolean,
    val isArchived: Boolean,
    /** M2. A topic's [title] is its own name; the contact it is with is still [peerTransportId]'s. */
    val kind: ConversationKind = if (isGroup) ConversationKind.Group else ConversationKind.Direct,
    /**
     * The person a direct chat or topic is with, or `null` for the group or a peer that never
     * announced itself. For a direct chat it equals [conversationId]; for a topic it does not.
     */
    val peerId: String? = if (kind == ConversationKind.Direct && isKnownContact) conversationId else null,
) {
    val hasUnread: Boolean get() = unreadCount > 0

    companion object {
        /** Conversation id of Server Mode's group thread. Mirrors `IncomingMessageCoordinator`. */
        const val BROADCAST_ID = "broadcast"
        const val BROADCAST_TITLE = "Group Chat"

        /**
         * Title for a conversation whose peer never announced an identity.
         *
         * The id is a raw Bluetooth address in that case, which is worth showing rather than
         * hiding: it is the honest answer to "who is this", and it is how a conversation
         * started before A1 still looks.
         */
        fun fallbackTitle(conversationId: String): String = conversationId
    }
}
