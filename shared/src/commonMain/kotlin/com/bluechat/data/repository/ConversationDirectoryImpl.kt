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

    override suspend fun createGroup(
        title: String?,
        members: List<String>,
        localPeerId: String,
    ): ConversationInfo? {
        // Never send a peer what its build cannot receive (D9).
        val able = members.distinct()
            .filter { peers.contactFor(it)?.supports(PeerProtocol.GROUPS) == true }
        if (able.isEmpty()) return null
        val id = Uuid.random().toString()
        dao.create(
            ConversationEntity(
                conversationId = id,
                kind = ConversationKind.Group.name,
                title = title?.trim()?.takeIf { it.isNotEmpty() },
                ownerId = localPeerId,
                createdAt = Clock.System.now().toEpochMilliseconds(),
            ),
            members = able,
        )
        return ConversationInfo(id, ConversationKind.Group, title, localPeerId, able)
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

    override suspend fun nameTopic(conversationId: String, ownerId: String, title: String?): Boolean {
        val clean = title?.trim()?.takeIf { it.isNotEmpty() }
        // A topic we have never heard of: file it as theirs, with us as its other member, so
        // a name can arrive before the first message does. `create` keeps an existing row, so
        // this cannot overwrite one.
        dao.create(
            ConversationEntity(
                conversationId = conversationId,
                kind = ConversationKind.Topic.name,
                title = clean,
                ownerId = ownerId,
                createdAt = Clock.System.now().toEpochMilliseconds(),
            ),
            members = listOf(ownerId),
        )
        // And for one we already knew, the title -- but only if it is really theirs to give.
        return dao.nameTopicOwnedBy(conversationId, ownerId, clean) > 0
    }

    override suspend fun topicsWeOwnWith(peerId: String): List<ConversationInfo> =
        dao.topicsWeOwnWith(identity.peerId, peerId).map {
            ConversationInfo(
                conversationId = it.conversationId,
                kind = ConversationKind.Topic,
                title = it.title,
                ownerId = it.ownerId,
                members = listOf(peerId),
            )
        }

    override suspend fun rememberGroup(
        conversationId: String,
        hostId: String,
        title: String?,
        members: List<String>,
    ) {
        // The host counts as a member: it is who the group is reached through, and its own
        // messages must be accepted like anybody else's.
        val everyone = (members + hostId).distinct().filterNot { it == identity.peerId }
        dao.rememberGroup(
            ConversationEntity(
                conversationId = conversationId,
                kind = ConversationKind.Group.name,
                title = title?.trim()?.takeIf { it.isNotEmpty() },
                ownerId = hostId,
                createdAt = Clock.System.now().toEpochMilliseconds(),
            ),
            members = everyone,
        )
    }

    override suspend fun addToGroup(conversationId: String, members: List<String>): ConversationInfo? {
        // Never send a peer what its build cannot receive (D9).
        val able = members.distinct()
            .filter { peers.contactFor(it)?.supports(PeerProtocol.GROUPS) == true }
        if (able.isEmpty()) return null
        // Stamped here, as the host, at the moment of adding: a member added now is not given
        // what was said before they were in the group (M6).
        val joinedAt = Clock.System.now().toEpochMilliseconds()
        if (!dao.addMembersToGroupWeHost(conversationId, identity.peerId, able, joinedAt)) return null
        // Read the membership back rather than adding to what the caller passed: whoever was
        // already in is in the group once, and the announcement must name all of them.
        return groupsWeHost().firstOrNull { it.conversationId == conversationId }
    }

    override suspend fun removeMember(conversationId: String, memberId: String) {
        dao.deleteMember(conversationId, memberId)
    }

    override suspend fun markLeft(conversationId: String): Boolean =
        dao.markLeft(conversationId, Clock.System.now().toEpochMilliseconds()) > 0

    override suspend fun leftAt(conversationId: String): Long? = dao.leftAt(conversationId)

    override suspend fun groupsWeHost(): List<ConversationInfo> =
        dao.groupsWeHost(identity.peerId).map {
            ConversationInfo(
                conversationId = it.conversationId,
                kind = ConversationKind.Group,
                title = it.title,
                ownerId = it.ownerId,
                members = dao.membersOf(it.conversationId),
            )
        }

    override suspend fun advanceCatchUp(conversationId: String, sentAt: Long) =
        dao.advanceSyncedUpTo(conversationId, sentAt)

    override suspend fun groupsToCatchUpOn(): List<GroupCatchUp> =
        dao.groupsToCatchUpOn(identity.peerId).map {
            GroupCatchUp(conversationId = it.conversationId, hostId = it.ownerId, since = it.syncedUpTo)
        }
}
