package com.bluechat.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

/** The interaction log (M6 §7). Append-only: there is no update and no delete but a conversation's. */
@Dao
interface InteractionEventDao {

    /**
     * Files an event, or does nothing if that conversation already has one with this id.
     *
     * IGNORE rather than a check-then-insert, so two frames arriving at once cannot both pass:
     * the unique index is what settles it, inside one statement.
     */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(event: InteractionEventEntity): Long

    /** Every event in a conversation, for the rules to fold. Oldest first by the author's clock. */
    @Query("SELECT * FROM interaction_events WHERE conversationId = :conversationId ORDER BY sentAt, messageId")
    fun observeFor(conversationId: String): Flow<List<InteractionEventEntity>>

    @Query("SELECT * FROM interaction_events WHERE conversationId = :conversationId ORDER BY sentAt, messageId")
    suspend fun eventsFor(conversationId: String): List<InteractionEventEntity>

    /** Goes with a conversation when it is deleted; see `ConversationDao.deleteConversation`. */
    @Query("DELETE FROM interaction_events WHERE conversationId = :conversationId")
    suspend fun deleteFor(conversationId: String)
}
