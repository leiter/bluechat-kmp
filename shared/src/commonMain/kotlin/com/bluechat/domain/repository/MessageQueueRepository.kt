package com.bluechat.domain.repository

import com.bluechat.domain.model.PendingMessage
import kotlinx.coroutines.flow.Flow

interface MessageQueueRepository {
    fun getPendingMessages(conversationId: String): Flow<List<PendingMessage>>
    fun getPendingCount(conversationId: String): Flow<Int>
    suspend fun queueMessage(conversationId: String, message: String): Long
    suspend fun removeMessage(id: Long)
    suspend fun incrementRetryCount(id: Long)
    suspend fun getMessagesToSend(conversationId: String): List<PendingMessage>
    suspend fun clearQueue(conversationId: String)
}
