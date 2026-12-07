package com.bluechat.data.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * Per-conversation state that cannot be derived from anything else.
 *
 * Deliberately *not* here: `lastMessageAt`, the message preview, and the unread count. Those
 * are facts about `chat_messages`, and storing a second copy would mean writing two tables on
 * every message and owning the bug where they disagree. They are computed instead, by
 * [ConversationDao.observeSummaries]. If that query ever becomes the bottleneck, caching it is
 * a measurable optimisation to make later -- not a shape to commit to now.
 *
 * What is left is genuinely conversation-owned: three flags the user sets.
 *
 * A row is created **lazily**, the first time one of those flags is set. A conversation with no
 * row simply has all three false, which is why the summary query LEFT JOINs this table. So the
 * absence of a row is meaningful and normal, not missing data.
 *
 * [conversationId] matches `chat_messages.conversationId`: a contact id for a direct chat, a
 * UUID for a topic (M2), or the literal `broadcast` for Server Mode's group thread.
 *
 * Since M2 a topic's row also says what it *is* ([kind], [title], [ownerId]) and is created
 * when the topic is, not lazily. A direct chat's row is still created lazily, by a flag.
 */
@Entity(tableName = "conversations")
data class ConversationEntity(
    @PrimaryKey
    val conversationId: String,
    val isPinned: Boolean = false,
    val isMuted: Boolean = false,
    val isArchived: Boolean = false,
    /**
     * M2: a `ConversationKind` name. The SQL default matters: the flag writes in
     * [ConversationDao] insert only the flags, and a direct chat's row is created that way.
     */
    @ColumnInfo(defaultValue = "Direct")
    val kind: String = "Direct",
    /** A topic's or group's name; `null` for a direct chat, which is named after the contact. */
    val title: String? = null,
    /** Who may change a topic or group: its creator or host. `null` for a direct chat. */
    val ownerId: String? = null,
    @ColumnInfo(defaultValue = "0")
    val createdAt: Long = 0,
)

/** M2: the *other* members of a topic or group. We are never listed; a direct chat has none. */
@Entity(tableName = "conversation_members", primaryKeys = ["conversationId", "contactId"])
data class ConversationMemberEntity(
    val conversationId: String,
    val contactId: String,
)
