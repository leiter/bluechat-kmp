package com.bluechat.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query

/** The host's record of who has read what in the groups it hosts (M4 §4.4 step 4). */
@Dao
interface GroupReadDao {

    /** Ignores a reader already recorded, so a repeated receipt does not inflate the count. */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun keep(row: GroupReadEntity)

    @Query("SELECT COUNT(*) FROM group_read WHERE conversationId = :conversationId AND messageUuid = :messageUuid")
    suspend fun countFor(conversationId: String, messageUuid: String): Int

    /**
     * Every message [authorId] wrote that somebody has read, newest first, with its count.
     *
     * For telling an author what it missed while it was away. Joined against the spool
     * because that is where authorship is recorded, which also bounds this to messages the
     * host still holds. Capped: a reconnection should cost the same whether a group is a day
     * or a year old, and an older message simply keeps the last tally its author heard.
     */
    @Query(
        """
        SELECT g.conversationId AS conversationId,
               g.messageUuid AS messageUuid,
               COUNT(r.readerId) AS readers
        FROM group_relay g
        JOIN group_read r
          ON r.conversationId = g.conversationId AND r.messageUuid = g.messageUuid
        WHERE g.senderId = :authorId
        GROUP BY g.conversationId, g.messageUuid
        ORDER BY MAX(g.sentAt) DESC
        LIMIT :limit
        """
    )
    suspend fun countsFor(authorId: String, limit: Int): List<GroupReadCountRow>

    @Query("DELETE FROM group_read WHERE conversationId = :conversationId")
    suspend fun deleteConversation(conversationId: String)

    @Query("DELETE FROM group_read")
    suspend fun deleteAll()
}
