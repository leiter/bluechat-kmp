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
     * What [requester] is owed, oldest first. `sentAt` is the author's clock, so two authors'
     * messages interleave by when they were written; `id` only breaks a tie.
     *
     * Never what [requester] wrote itself: a member's watermark moves only on messages it
     * *receives*, so without this it would be handed everything it ever wrote in the group,
     * every time it reconnects.
     */
    @Query(
        """
        SELECT * FROM group_relay
        WHERE conversationId = :conversationId AND sentAt > :since AND senderId != :requester
        ORDER BY sentAt ASC, id ASC
        """
    )
    suspend fun since(conversationId: String, since: Long, requester: String): List<GroupRelayEntity>

    /** Who wrote a message we hold, so a read count can be sent back to them (step 4). */
    @Query(
        "SELECT senderId FROM group_relay WHERE conversationId = :conversationId AND messageUuid = :messageUuid LIMIT 1"
    )
    suspend fun authorOf(conversationId: String, messageUuid: String): String?

    @Query("DELETE FROM group_relay WHERE conversationId = :conversationId")
    suspend fun deleteConversation(conversationId: String)

    /** For "remove this identity from this phone" (§6.3), which must leave no message behind. */
    @Query("DELETE FROM group_relay")
    suspend fun deleteAll()
}
