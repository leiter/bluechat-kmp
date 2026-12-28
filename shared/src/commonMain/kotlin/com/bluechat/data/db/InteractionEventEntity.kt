package com.bluechat.data.db

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * One interaction event (M6 §7): a vote's start, somebody's answer, its close -- and later an
 * estimate or a move in a game.
 *
 * **One table for every kind**, as §7 says. The state of an interaction is a pure function of
 * its events, so the table is an append-only log and nothing in it is ever updated: a voter who
 * changes their mind writes a second answer, and the rules decide which one counts.
 *
 * [event] is the kind-specific body, kept as JSON. A build that does not know [kind] still
 * stores it, which is what lets a newer event type arrive without making the conversation
 * unreadable.
 */
@Entity(
    tableName = "interaction_events",
    indices = [
        // How a re-delivered event is dropped: the same rule as `chat_messages`, and for the
        // same reasons -- a host's catch-up hands back what is already filed, and D2's
        // tap-to-retry can repeat a send the peer did receive. Per conversation, not globally.
        Index(value = ["conversationId", "messageId"], unique = true),
        Index(value = ["conversationId", "interactionId"]),
    ],
)
data class InteractionEventEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    /** The conversation this belongs to: a group, a topic, or the peer id of a direct chat. */
    val conversationId: String,
    /** Which interaction within that conversation; chosen by whoever started it. */
    val interactionId: String,
    val kind: String,
    /** The author. On a relayed event that is not the peer it reached us from. */
    val senderId: String,
    val messageId: String,
    /** The author's clock, which is the only ordering two devices can agree on. */
    val sentAt: Long,
    val event: String,
)
