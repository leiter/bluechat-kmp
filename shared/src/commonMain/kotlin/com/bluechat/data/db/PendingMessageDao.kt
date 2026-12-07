package com.bluechat.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface PendingMessageDao {
    @Query("SELECT * FROM pending_messages WHERE conversationId = :conversationId ORDER BY createdAt ASC")
    fun getPendingMessagesForConversation(conversationId: String): Flow<List<PendingMessageEntity>>

    @Query("SELECT * FROM pending_messages WHERE conversationId = :conversationId ORDER BY createdAt ASC")
    suspend fun getPendingMessagesForConversationOnce(conversationId: String): List<PendingMessageEntity>

    @Query("SELECT COUNT(*) FROM pending_messages WHERE conversationId = :conversationId")
    fun getPendingCountForConversation(conversationId: String): Flow<Int>

    @Insert
    suspend fun insert(message: PendingMessageEntity): Long

    @Query("DELETE FROM pending_messages WHERE id = :id")
    suspend fun delete(id: Long)

    @Query("UPDATE pending_messages SET retryCount = retryCount + 1 WHERE id = :id")
    suspend fun incrementRetryCount(id: Long)

    @Query("DELETE FROM pending_messages WHERE conversationId = :conversationId")
    suspend fun deleteAllForConversation(conversationId: String)
}
