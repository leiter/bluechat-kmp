package com.bluechat.domain.model

data class ChatMessage(
    val id: Long = 0,
    val conversationId: String,
    val message: String,
    val isFromLocalUser: Boolean,
    val timestamp: Long = 0,
    val deliveryStatus: DeliveryStatus = DeliveryStatus.Sent,
    val messageUuid: String = "",
    val readAt: Long? = null,
    /**
     * Who wrote it: the author's peer id, or `null` for our own. Until M2 the conversation
     * said who the sender was; a group (M4) has several.
     */
    val senderId: String? = null,
    /**
     * M4 §4.4 step 4: how many of a group message's other members have read it, as its host
     * counted, out of how many there are. Both null unless this is a group message of ours
     * that somebody has read.
     */
    val groupReaders: Int? = null,
    val groupMembers: Int? = null,
)
