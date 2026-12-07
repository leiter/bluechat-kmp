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
)
