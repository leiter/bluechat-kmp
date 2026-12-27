package com.bluechat.data.db

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "chat_messages")
data class ChatMessageEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    val conversationId: String,
    val message: String,
    val isFromLocalUser: Boolean,
    val timestamp: Long,
    val deliveryStatus: String = "Sent",
    val messageUuid: String = "",
    val readAt: Long? = null,
    /** M2: who wrote it -- the author's peer id; `null` for our own messages. */
    val senderId: String? = null,
    /**
     * M4 §4.4 step 4: how many of a group message's other members have read it, as the host
     * counted them, and how many there are. Both null for a direct chat, a topic, and a group
     * message nobody has read yet.
     *
     * Kept on the message rather than derived, because the number is the host's answer and
     * this phone has no way to work it out: a member sees only its own reading.
     */
    val groupReaders: Int? = null,
    val groupMembers: Int? = null,
)
