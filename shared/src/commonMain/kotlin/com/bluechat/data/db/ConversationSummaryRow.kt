package com.bluechat.data.db

/**
 * One row of [ConversationDao.observeSummaries]: a conversation joined to the contact it is
 * with and to its own flags, with the message-derived fields computed.
 *
 * Nullable contact columns are the normal case, not an error -- the `broadcast` thread is with
 * nobody, and a conversation can exist with a peer that has not yet announced an identity.
 */
data class ConversationSummaryRow(
    val conversationId: String,
    val lastMessageAt: Long,
    val preview: String?,
    val previewIsFromLocalUser: Boolean,
    val unreadCount: Int,
    val contactId: String?,
    val announcedName: String?,
    val nickname: String?,
    val peerTransportId: String?,
    val peerReachedAsServer: Boolean?,
    val isBlocked: Boolean?,
    val isPinned: Boolean,
    val isMuted: Boolean,
    val isArchived: Boolean,
    /** M2: a `ConversationKind` name; `null` when the conversation has no row (direct, no flags). */
    val kind: String? = null,
    /** M2: a topic's or group's own name. */
    val title: String? = null,
    /** M4: a group's host, which is what tells one this phone hosts from one it belongs to. */
    val ownerId: String? = null,
)
