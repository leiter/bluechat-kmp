package com.bluechat.testing

import com.bluechat.data.db.GroupRelayDao
import com.bluechat.data.db.GroupRelayEntity

/** A host's store-and-forward spool in memory (M4 §4.4, D3). */
class InMemoryGroupRelayDao : GroupRelayDao {
    private val rows = mutableListOf<GroupRelayEntity>()

    /** What is held, in insertion order; tests read it directly. */
    val held: List<GroupRelayEntity> get() = rows.toList()

    private var nextId = 1L

    override suspend fun keep(row: GroupRelayEntity) {
        // The unique index the real table carries: the same message twice adds nothing.
        val already = rows.any {
            it.conversationId == row.conversationId &&
                it.senderId == row.senderId &&
                it.messageUuid == row.messageUuid
        }
        if (!already) rows += row.copy(id = nextId++)
    }

    override suspend fun since(conversationId: String, since: Long, requester: String): List<GroupRelayEntity> =
        rows.filter { it.conversationId == conversationId && it.sentAt > since && it.senderId != requester }
            .sortedWith(compareBy({ it.sentAt }, { it.id }))

    override suspend fun authorOf(conversationId: String, messageUuid: String): String? =
        rows.firstOrNull { it.conversationId == conversationId && it.messageUuid == messageUuid }?.senderId

    override suspend fun deleteConversation(conversationId: String) {
        rows.removeAll { it.conversationId == conversationId }
    }

    override suspend fun deleteAll() = rows.clear()
}
