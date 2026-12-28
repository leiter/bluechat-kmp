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
          AND sentAt >= COALESCE(
                (SELECT joinedAt FROM conversation_members
                  WHERE conversationId = :conversationId AND contactId = :requester),
                0)
        ORDER BY sentAt ASC, id ASC
        """
    )
    /**
     * What [requester] is owed, newer than [since] and **not older than they are** (M6,
     * 2026-12-28): a member added to a group that already had an audience is not handed what
     * was said before they were in it. The people who spoke could not have known they would be
     * reading it -- the group did not include them.
     *
     * The clamp is in the SQL and not in the caller so that there is one place to get it wrong.
     * `COALESCE(..., 0)` keeps a row written before the column existed, and any requester whose
     * membership row has gone, behaving exactly as before rather than being given nothing: a
     * missing join time must not silently empty somebody's catch-up.
     */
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
