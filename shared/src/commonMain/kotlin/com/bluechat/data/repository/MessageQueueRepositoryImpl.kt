package com.bluechat.data.repository

import com.bluechat.data.db.PendingMessageDao
import com.bluechat.data.db.PendingMessageEntity
import com.bluechat.domain.model.PendingMessage
import com.bluechat.domain.repository.MessageQueueRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlin.time.Clock

class MessageQueueRepositoryImpl(
    private val dao: PendingMessageDao,
) : MessageQueueRepository {

    override fun getPendingMessages(conversationId: String): Flow<List<PendingMessage>> {
        return dao.getPendingMessagesForConversation(conversationId).map { entities ->
            entities.map { it.toDomain() }
        }
    }

    override fun getPendingCount(conversationId: String): Flow<Int> {
        return dao.getPendingCountForConversation(conversationId)
    }

    override suspend fun queueMessage(conversationId: String, message: String): Long {
        val entity = PendingMessageEntity(
            conversationId = conversationId,
            message = message,
            createdAt = Clock.System.now().toEpochMilliseconds(),
        )
        return dao.insert(entity)
    }

    override suspend fun removeMessage(id: Long) {
        dao.delete(id)
    }

    override suspend fun incrementRetryCount(id: Long) {
        dao.incrementRetryCount(id)
    }

    override suspend fun getMessagesToSend(conversationId: String): List<PendingMessage> {
        return dao.getPendingMessagesForConversationOnce(conversationId).map { it.toDomain() }
    }

    override suspend fun clearQueue(conversationId: String) {
        dao.deleteAllForConversation(conversationId)
    }
}

private fun PendingMessageEntity.toDomain() = PendingMessage(
    id = id,
    conversationId = conversationId,
    message = message,
    createdAt = createdAt,
    retryCount = retryCount,
)
