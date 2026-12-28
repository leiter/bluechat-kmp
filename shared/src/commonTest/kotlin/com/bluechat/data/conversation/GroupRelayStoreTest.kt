package com.bluechat.data.conversation

import com.bluechat.data.identity.AuthorSignature
import com.bluechat.data.identity.KeyPairIdentity
import com.bluechat.data.protocol.Envelope
import com.bluechat.domain.model.ConversationInfo
import com.bluechat.domain.model.ConversationKind
import com.bluechat.domain.model.GroupCatchUp
import com.bluechat.domain.repository.ConversationDirectory
import com.bluechat.testing.InMemoryGroupRelayDao
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** A host's store-and-forward: what it keeps, and who may have it (M4 §4.4 step 3, D3). */
class GroupRelayStoreTest {
    private val us = KeyPairIdentity.generate()
    private val alice = KeyPairIdentity.generate()
    private val bob = KeyPairIdentity.generate()
    private val carol = KeyPairIdentity.generate()
    private val stranger = KeyPairIdentity.generate().peerId

    private val dao = InMemoryGroupRelayDao()

    private class FakeDirectory(var info: ConversationInfo?) : ConversationDirectory {
        override suspend fun find(conversationId: String) = info?.takeIf { it.conversationId == conversationId }
        override suspend fun createTopic(peerId: String, localPeerId: String, title: String?) = null
        override suspend fun createGroup(title: String?, members: List<String>, localPeerId: String) = null
        override suspend fun nameTopic(conversationId: String, ownerId: String, title: String?) = false

        override suspend fun topicsWeOwnWith(peerId: String): List<ConversationInfo> = emptyList()

        override suspend fun rememberGroup(conversationId: String, hostId: String, title: String?, members: List<String>) = Unit
        override suspend fun markLeft(conversationId: String): Boolean = false

        override suspend fun leftAt(conversationId: String): Long? = null

        override suspend fun removeMember(conversationId: String, memberId: String) = Unit

        override suspend fun addToGroup(conversationId: String, members: List<String>): ConversationInfo? = null

        override suspend fun groupsWeHost(): List<ConversationInfo> = emptyList()
        override suspend fun rememberTopic(conversationId: String, peerId: String) = Unit
        override suspend fun advanceCatchUp(conversationId: String, sentAt: Long) = Unit
        override suspend fun groupsToCatchUpOn() = emptyList<GroupCatchUp>()
    }

    private fun ourGroup(
        kind: ConversationKind = ConversationKind.Group,
        ownerId: String = us.peerId,
    ) = ConversationInfo(GROUP, kind, "Team", ownerId, listOf(alice.peerId, bob.peerId, carol.peerId))

    private fun storeFor(info: ConversationInfo?) = GroupRelayStore(dao, FakeDirectory(info), us)

    private fun message(from: KeyPairIdentity, body: String, sentAt: Long) = AuthorSignature.sign(
        from,
        Envelope.Text(from.peerId, messageId = "m-$body", sentAt = sentAt, body = body, conversationId = GROUP),
    )

    @Test
    fun `a member who was away is given what it missed - oldest first`() = runTest {
        val store = storeFor(ourGroup())
        store.keep(message(alice, "first", sentAt = 10))
        store.keep(message(bob, "second", sentAt = 20))
        store.keep(message(alice, "third", sentAt = 30))

        // Carol wrote none of them, so all three are hers to catch up on.
        val owed = store.backlogFor(GROUP, requester = carol.peerId, since = 10)

        assertEquals(listOf("second", "third"), owed.filterIsInstance<Envelope.Text>().map { it.body }, "strictly newer than `since`")
    }

    @Test
    fun `what comes back still verifies - signature and all`() = runTest {
        // The point of keeping the envelope whole: a copy rebuilt from columns would lose the
        // author's clock, and the signature covers it.
        val store = storeFor(ourGroup())
        val original = message(alice, "hello", sentAt = 10)
        store.keep(original)

        val owed = store.backlogFor(GROUP, requester = bob.peerId, since = 0).single()

        assertEquals(original, owed)
        assertTrue(AuthorSignature.verifies(owed))
    }

    @Test
    fun `the same message twice is held once`() = runTest {
        val store = storeFor(ourGroup())
        val once = message(alice, "hello", sentAt = 10)
        store.keep(once)
        store.keep(once)

        assertEquals(1, store.backlogFor(GROUP, requester = bob.peerId, since = 0).size)
    }

    @Test
    fun `a member is not sent its own messages back`() = runTest {
        // Its watermark only moves on messages it *receives*, so without this the host hands a
        // member everything it ever wrote in the group on every reconnection.
        val store = storeFor(ourGroup())
        store.keep(message(alice, "mine", sentAt = 10))
        store.keep(message(bob, "theirs", sentAt = 20))

        val owed = store.backlogFor(GROUP, requester = alice.peerId, since = 0)

        assertEquals(listOf("theirs"), owed.filterIsInstance<Envelope.Text>().map { it.body })
    }

    @Test
    fun `somebody who is not in the group is told nothing`() = runTest {
        val store = storeFor(ourGroup())
        store.keep(message(alice, "hello", sentAt = 10))

        assertTrue(store.backlogFor(GROUP, requester = stranger, since = 0).isEmpty())
    }

    @Test
    fun `a group we only belong to has no backlog of ours to give`() = runTest {
        // Alice hosts it. We hold nothing for it and answer for nobody.
        val store = storeFor(ourGroup(ownerId = alice.peerId))
        store.keep(message(alice, "hello", sentAt = 10))

        assertTrue(store.backlogFor(GROUP, requester = bob.peerId, since = 0).isEmpty())
    }

    @Test
    fun `a topic has no backlog`() = runTest {
        val store = storeFor(ourGroup(kind = ConversationKind.Topic))
        store.keep(message(alice, "hello", sentAt = 10))

        assertTrue(store.backlogFor(GROUP, requester = bob.peerId, since = 0).isEmpty())
    }

    @Test
    fun `a conversation this phone has never heard of has no backlog`() = runTest {
        val store = storeFor(null)
        assertTrue(store.backlogFor(GROUP, requester = bob.peerId, since = 0).isEmpty())
    }

    @Test
    fun `a direct message is never kept`() = runTest {
        val store = storeFor(ourGroup())
        store.keep(Envelope.Text(alice.peerId, "m", 0L, "just to you"))

        assertTrue(dao.held.isEmpty())
    }

    private companion object {
        const val GROUP = "group-1"
    }
}
