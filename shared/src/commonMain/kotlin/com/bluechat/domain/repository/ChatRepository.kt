package com.bluechat.domain.repository

import com.bluechat.domain.model.ChatMessage
import com.bluechat.domain.model.DeliveryStatus
import kotlinx.coroutines.flow.Flow

interface ChatRepository {
    fun getMessagesForConversation(conversationId: String): Flow<List<ChatMessage>>
    suspend fun insertMessage(message: ChatMessage): Long

    /**
     * Stores a message that arrived from a peer, unless its conversation already has one with
     * the same [ChatMessage.messageUuid].
     *
     * @return false when it was already there, which is a re-delivery: it must not be filed
     *   again and must not be announced again.
     */
    suspend fun insertIncomingMessage(message: ChatMessage): Boolean
    suspend fun updateMessageStatus(id: Long, status: DeliveryStatus)
    suspend fun updateMessageStatusByUuid(messageUuid: String, status: DeliveryStatus, readAt: Long? = null)

    /**
     * M4 §4.4 step 4: records a group host's count of who has read one of our group messages.
     *
     * Separate from [updateMessageStatusByUuid]: a group message has no single "Read" moment,
     * and the count is the host's answer rather than a status this phone could work out.
     */
    suspend fun setGroupReadCount(messageUuid: String, readers: Int, members: Int)
    suspend fun getMessageByUuid(messageUuid: String): ChatMessage?
    suspend fun getUnreadMessages(conversationId: String): List<ChatMessage>
    suspend fun markMessageAsRead(id: Long, readAt: Long)
    suspend fun deleteMessagesForConversation(conversationId: String)
}
