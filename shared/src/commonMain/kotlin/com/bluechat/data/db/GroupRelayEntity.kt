package com.bluechat.data.db

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * What a group's host holds so a member that was away can be given it later (M4 §4.4 step 3,
 * D3). Only the host of a group writes rows here.
 *
 * It keeps **the author's envelope as it arrived**, serialised, rather than the fields to
 * rebuild one from. Two reasons, both of which cost a redelivery its signature otherwise:
 * - the signature is over the envelope's exact fields, `sentAt` among them, and
 *   `chat_messages.timestamp` is when *we* received it, not the author's clock;
 * - a field added to `Envelope.Text` later would be dropped by anything that rebuilt the
 *   envelope from columns, and the signature would stop verifying with no obvious cause.
 *
 * This is relay state, not the user's history: the host already files its own copy in
 * `chat_messages` like any other message, and an export (M5) does not carry these rows.
 */
@Entity(
    tableName = "group_relay",
    // A replayed or re-relayed message must not be kept, or answered, twice.
    indices = [Index(value = ["conversationId", "senderId", "messageUuid"], unique = true)],
)
data class GroupRelayEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    val conversationId: String,
    /** The author, which on a relayed message is not the peer it reached us from. */
    val senderId: String,
    val messageUuid: String,
    /** The author's clock: what a member's `Envelope.Sync.since` is compared against. */
    val sentAt: Long,
    /** `Envelope.Text` as JSON, signature included. */
    val envelope: String,
)
