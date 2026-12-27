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

    @Query("DELETE FROM group_read WHERE conversationId = :conversationId")
    suspend fun deleteConversation(conversationId: String)

    @Query("DELETE FROM group_read")
    suspend fun deleteAll()
}
