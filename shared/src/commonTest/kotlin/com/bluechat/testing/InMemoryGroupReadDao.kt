package com.bluechat.testing

import com.bluechat.data.db.GroupReadCountRow
import com.bluechat.data.db.GroupReadDao
import com.bluechat.data.db.GroupReadEntity

/**
 * A host's tally of who has read what, in memory (M4 §4.4 step 4).
 *
 * [relay] is the spool, where authorship lives: the real `countsFor` is a join against it,
 * so without one this fake can answer nothing about who wrote what.
 */
class InMemoryGroupReadDao(private val relay: InMemoryGroupRelayDao? = null) : GroupReadDao {
    private val rows = mutableListOf<GroupReadEntity>()

    /** What has been recorded; tests read it directly. */
    val recorded: List<GroupReadEntity> get() = rows.toList()

    private var nextId = 1L

    override suspend fun keep(row: GroupReadEntity) {
        // The unique index the real table carries: one reader counts once, however many
        // receipts arrive -- a member sends one every time it opens the conversation.
        val already = rows.any {
            it.conversationId == row.conversationId &&
                it.messageUuid == row.messageUuid &&
                it.readerId == row.readerId
        }
        if (!already) rows += row.copy(id = nextId++)
    }

    override suspend fun countFor(conversationId: String, messageUuid: String): Int =
        rows.count { it.conversationId == conversationId && it.messageUuid == messageUuid }

    override suspend fun countsFor(authorId: String, limit: Int): List<GroupReadCountRow> {
        val theirs = relay?.held.orEmpty().filter { it.senderId == authorId }
        return theirs
            .sortedByDescending { it.sentAt }
            .mapNotNull { held ->
                val readers = countFor(held.conversationId, held.messageUuid)
                GroupReadCountRow(held.conversationId, held.messageUuid, readers)
                    .takeIf { readers > 0 }
            }
            .distinctBy { it.conversationId to it.messageUuid }
            .take(limit)
    }

    override suspend fun deleteConversation(conversationId: String) {
        rows.removeAll { it.conversationId == conversationId }
    }

    override suspend fun deleteAll() = rows.clear()
}
