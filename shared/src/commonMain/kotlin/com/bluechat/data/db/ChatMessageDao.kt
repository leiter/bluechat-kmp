package com.bluechat.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface ChatMessageDao {
    @Query("SELECT * FROM chat_messages WHERE conversationId = :conversationId ORDER BY timestamp ASC")
    fun getMessagesForConversation(conversationId: String): Flow<List<ChatMessageEntity>>

    @Insert
    suspend fun insert(message: ChatMessageEntity): Long

    @Query("UPDATE chat_messages SET deliveryStatus = :status WHERE id = :id")
    suspend fun updateMessageStatus(id: Long, status: String)

    @Query("UPDATE chat_messages SET deliveryStatus = :status, readAt = :readAt WHERE messageUuid = :messageUuid")
    suspend fun updateMessageStatusByUuid(messageUuid: String, status: String, readAt: Long?)

    /** M4 §4.4 step 4: the host's count of who has read one of our group messages. */
    @Query(
        """
        UPDATE chat_messages SET groupReaders = :readers, groupMembers = :members
        WHERE messageUuid = :messageUuid
        """
    )
    suspend fun updateGroupReadCount(messageUuid: String, readers: Int, members: Int)

    @Query("SELECT * FROM chat_messages WHERE messageUuid = :messageUuid LIMIT 1")
    suspend fun getMessageByUuid(messageUuid: String): ChatMessageEntity?

    @Query("SELECT * FROM chat_messages WHERE conversationId = :conversationId AND isFromLocalUser = 0 AND readAt IS NULL ORDER BY timestamp ASC")
    suspend fun getUnreadMessagesForConversation(conversationId: String): List<ChatMessageEntity>

    @Query("UPDATE chat_messages SET readAt = :readAt WHERE id = :id")
    suspend fun markMessageAsRead(id: Long, readAt: Long)

    @Query("DELETE FROM chat_messages WHERE conversationId = :conversationId")
    suspend fun deleteMessagesForConversation(conversationId: String)

    /** Every message, for an export (M5). */
    @Query("SELECT * FROM chat_messages ORDER BY id")
    suspend fun getAll(): List<ChatMessageEntity>

    @Insert
    suspend fun insertAll(messages: List<ChatMessageEntity>)

    /** Only "Remove this identity from this phone" (design §6.3) empties the table. */
    @Query("DELETE FROM chat_messages")
    suspend fun deleteAll()
}
