package com.bluechat.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query

@Dao
interface GroupRelayDao {

    /** Ignores a message already held: a relay or a replay must not double the backlog. */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun keep(row: GroupRelayEntity)

    /**
     * What a member is owed, oldest first. `sentAt` is the author's clock, so two authors'
     * messages interleave by when they were written; `id` only breaks a tie.
     */
    @Query(
        """
        SELECT * FROM group_relay
        WHERE conversationId = :conversationId AND sentAt > :since
        ORDER BY sentAt ASC, id ASC
        """
    )
    suspend fun since(conversationId: String, since: Long): List<GroupRelayEntity>

    @Query("DELETE FROM group_relay WHERE conversationId = :conversationId")
    suspend fun deleteConversation(conversationId: String)

    /** For "remove this identity from this phone" (§6.3), which must leave no message behind. */
    @Query("DELETE FROM group_relay")
    suspend fun deleteAll()
}
