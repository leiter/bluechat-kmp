package com.bluechat.data.db

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * Who has read which group message (M4 §4.4 step 4). Only a group's **host** writes rows here.
 *
 * The host counts, and tells the author a number. It does not pass the receipts themselves on,
 * because a relayed receipt could not be believed: only `Envelope.Text` carries an author
 * signature, so a forwarded `ReadReceipt` names whoever the forwarder says it does. The host
 * is therefore trusted to count honestly -- which is strictly less than it is already trusted
 * with, since it can simply drop a message instead.
 *
 * Relay state, like `group_relay`: not the user's history, not exported, removed by §6.3.
 */
@Entity(
    tableName = "group_read",
    // One reader counts once, however many times the receipt arrives -- a member re-reads a
    // conversation every time it opens, and each open sends a receipt for everything unread.
    indices = [Index(value = ["conversationId", "messageUuid", "readerId"], unique = true)],
)
data class GroupReadEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    val conversationId: String,
    val messageUuid: String,
    /** The member that read it, taken from its link's gate -- never from the envelope. */
    val readerId: String,
)

/** One of an author's messages and how many members have read it ([GroupReadDao.countsFor]). */
data class GroupReadCountRow(
    val conversationId: String,
    val messageUuid: String,
    val readers: Int,
)
