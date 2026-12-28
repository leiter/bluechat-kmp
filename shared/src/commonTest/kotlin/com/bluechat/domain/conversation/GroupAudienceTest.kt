package com.bluechat.domain.conversation

import com.bluechat.data.identity.KeyPairIdentity
import com.bluechat.domain.model.ConversationInfo
import com.bluechat.domain.model.ConversationKind
import com.bluechat.domain.model.GroupCatchUp
import com.bluechat.domain.repository.ConversationDirectory
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Which messages the host relays, and to whom (M4 §4.4, D10). */
class GroupAudienceTest {
    private val us = KeyPairIdentity.generate()
    private val alice = KeyPairIdentity.generate().peerId
    private val bob = KeyPairIdentity.generate().peerId
    private val carol = KeyPairIdentity.generate().peerId

    private class FakeDirectory(private val known: ConversationInfo?) : ConversationDirectory {
        override suspend fun find(conversationId: String): ConversationInfo? =
            known?.takeIf { it.conversationId == conversationId }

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

    private fun audienceFor(info: ConversationInfo?) = GroupAudience(FakeDirectory(info), us)

    private fun group(
        ownerId: String? = null,
        members: List<String> = listOf(alice, bob, carol),
        kind: ConversationKind = ConversationKind.Group,
    ) = ConversationInfo(
        conversationId = GROUP,
        kind = kind,
        title = "Team",
        ownerId = ownerId ?: us.peerId,
        members = members,
    )

    @Test
    fun `everyone in the group but the author`() = runTest {
        assertEquals(listOf(bob, carol), audienceFor(group())(GROUP, author = alice))
    }

    @Test
    fun `a conversation this phone has never heard of reaches nobody`() = runTest {
        assertTrue(audienceFor(null)(GROUP, author = alice).isEmpty())
    }

    @Test
    fun `a topic is not relayed`() = runTest {
        // Its one other member is reached directly; relaying would send them their own message.
        val topic = group(kind = ConversationKind.Topic, members = listOf(alice, bob))
        assertTrue(audienceFor(topic)(GROUP, author = alice).isEmpty())
    }

    @Test
    fun `only the host relays`() = runTest {
        // We are a member of Alice's group, not its host. Re-sending what she relayed to us
        // would loop, and we have no say in who else is in it.
        assertTrue(audienceFor(group(ownerId = alice))(GROUP, author = bob).isEmpty())
    }

    @Test
    fun `a group of one reaches nobody once its author is taken out`() = runTest {
        assertTrue(audienceFor(group(members = listOf(alice)))(GROUP, author = alice).isEmpty())
    }

    private companion object {
        const val GROUP = "group-1"
    }
}
