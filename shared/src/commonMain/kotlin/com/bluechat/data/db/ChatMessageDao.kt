package com.bluechat.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Transaction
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

    @Query(
        "SELECT COUNT(*) FROM chat_messages WHERE conversationId = :conversationId AND messageUuid = :messageUuid"
    )
    suspend fun countWithUuid(conversationId: String, messageUuid: String): Int

    /**
     * Stores an inbound message unless this conversation already has it, returning -1 when it
     * does.
     *
     * A message can arrive twice by several honest routes: a host's catch-up handing back
     * something already filed, a sender retrying after a write deadline marked a message
     * Failed that in fact arrived (D2), or two paths to the same phone. The sender's own id is
     * what settles it -- `timestamp` is our arrival time and differs on every delivery.
     *
     * Per **conversation**, not globally: a direct message is deliberately mirrored into the
     * `broadcast` thread with the same id (defect #14), and that second row is not a duplicate.
     *
     * A blank id is never matched: builds that send none would otherwise collapse into one
     * message. One transaction, so two frames arriving at once cannot both pass the check.
     */
    @Transaction
    suspend fun insertIfNew(message: ChatMessageEntity): Long {
        if (message.messageUuid.isNotBlank() &&
            countWithUuid(message.conversationId, message.messageUuid) > 0
        ) {
            return -1L
        }
        return insert(message)
    }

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
