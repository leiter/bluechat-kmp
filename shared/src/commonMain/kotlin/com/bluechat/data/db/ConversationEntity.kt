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
    /**
     * M4 (D3): the author's clock on the newest group message we have for this conversation,
     * and so what a catch-up asks the host for next time (`Envelope.Sync.since`). 0 when we
     * have none.
     *
     * A watermark rather than a `MAX(sentAt)` over the messages, because `chat_messages` keeps
     * when a message *reached* us, not when it was written -- see `GroupRelayEntity`. It only
     * ever moves forward, so a message that arrives out of order cannot pull it back and make
     * the host repeat what we already have.
     */
    val syncedUpTo: Long = 0,
    /**
     * M6: when we left this group, or `null` while we are still in it.
     *
     * The history stays. Somebody who leaves a group said those things and may want to read
     * them; throwing them away is a separate act (deleting the conversation), and doing both at
     * once would mean a mis-tap could not be undone. What `leftAt` stops is *writing*: the
     * composer goes, and intake no longer files anything new for it.
     */
    val leftAt: Long? = null,
)

/** M2: the *other* members of a topic or group. We are never listed; a direct chat has none. */
@Entity(tableName = "conversation_members", primaryKeys = ["conversationId", "contactId"])
data class ConversationMemberEntity(
    val conversationId: String,
    val contactId: String,
    /**
     * M6 (D-backlog, 2026-12-28): when this member joined, in *our* clock, or 0 for a row
     * written before the column existed.
     *
     * Only the host's copy matters, because only the host answers a catch-up. It is our clock
     * and not the member's because it is compared against `group_relay.sentAt`, which is each
     * author's clock as the signature covers it -- the two are not the same scale, and the host
     * is the one phone that saw both the message arrive and the member join. That makes the
     * cut approximate across badly-set clocks, which is the right way round: a message whose
     * author's clock runs fast is withheld rather than leaked.
     */
    @ColumnInfo(defaultValue = "0")
    val joinedAt: Long = 0,
)

/**
 * One group a member must ask its host about when a link to that host comes up (M4, D3).
 *
 * Only groups somebody else hosts: this phone's own groups have nothing to catch up on, being
 * where the backlog is kept.
 */
data class GroupCatchUpRow(
    val conversationId: String,
    val ownerId: String,
    val syncedUpTo: Long,
)
