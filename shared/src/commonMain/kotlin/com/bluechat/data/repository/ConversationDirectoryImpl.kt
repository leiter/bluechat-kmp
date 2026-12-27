package com.bluechat.data.repository

import com.bluechat.data.db.ConversationDao
import com.bluechat.data.db.ConversationEntity
import com.bluechat.domain.model.Conversation
import com.bluechat.domain.identity.LocalIdentity
import com.bluechat.domain.model.ConversationInfo
import com.bluechat.domain.model.GroupCatchUp
import com.bluechat.domain.model.ConversationKind
import com.bluechat.domain.model.PeerProtocol
import com.bluechat.domain.repository.ConversationDirectory
import com.bluechat.domain.repository.PeerDirectory
import kotlin.time.Clock
import kotlin.uuid.Uuid

class ConversationDirectoryImpl(
    private val dao: ConversationDao,
    private val peers: PeerDirectory,
    private val identity: LocalIdentity,
) : ConversationDirectory {

    override suspend fun find(conversationId: String): ConversationInfo? {
        // The host's group thread predates conversation rows and has none of its own (M4
        // gives groups real ids and members).
        if (conversationId == Conversation.BROADCAST_ID) {
            return ConversationInfo(conversationId, ConversationKind.Group, null, null, emptyList())
        }
        val row = dao.find(conversationId) ?: return null
        val kind = ConversationKind.entries.firstOrNull { it.name == row.kind } ?: ConversationKind.Direct
        return ConversationInfo(
            conversationId = row.conversationId,
            kind = kind,
            title = row.title,
            ownerId = row.ownerId,
            members = dao.membersOf(conversationId),
        )
    }

    override suspend fun createTopic(peerId: String, localPeerId: String, title: String?): ConversationInfo? {
        // Never send a peer what its build cannot receive (D9): a build before M2 would file
        // every message of this topic in the direct chat.
        if (peers.contactFor(peerId)?.supports(PeerProtocol.CONVERSATIONS) != true) return null
        val id = Uuid.random().toString()
        dao.create(topic(id, title, ownerId = localPeerId), members = listOf(peerId))
        return ConversationInfo(id, ConversationKind.Topic, title, localPeerId, listOf(peerId))
    }

    override suspend fun rememberTopic(conversationId: String, peerId: String) {
        dao.create(topic(conversationId, title = null, ownerId = peerId), members = listOf(peerId))
    }

    private fun topic(id: String, title: String?, ownerId: String) = ConversationEntity(
        conversationId = id,
        kind = ConversationKind.Topic.name,
        title = title?.trim()?.takeIf { it.isNotEmpty() },
        ownerId = ownerId,
        createdAt = Clock.System.now().toEpochMilliseconds(),
    )

    override suspend fun advanceCatchUp(conversationId: String, sentAt: Long) =
        dao.advanceSyncedUpTo(conversationId, sentAt)

    override suspend fun groupsToCatchUpOn(): List<GroupCatchUp> =
        dao.groupsToCatchUpOn(identity.peerId).map {
            GroupCatchUp(conversationId = it.conversationId, hostId = it.ownerId, since = it.syncedUpTo)
        }
}
