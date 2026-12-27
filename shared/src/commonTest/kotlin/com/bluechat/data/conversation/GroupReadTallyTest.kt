package com.bluechat.data.conversation

import com.bluechat.data.identity.KeyPairIdentity
import com.bluechat.data.protocol.Envelope
import com.bluechat.testing.InMemoryConversationDirectory
import com.bluechat.testing.InMemoryGroupReadDao
import com.bluechat.testing.InMemoryGroupRelayDao
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** The host's side of M4 §4.4 step 4: who has read what, and what the author is told. */
class GroupReadTallyTest {

    private val identity = KeyPairIdentity.generate()
    private val relay = InMemoryGroupRelayDao()
    private val reads = InMemoryGroupReadDao(relay)
    private val directory = InMemoryConversationDirectory(localPeerId = identity.peerId)
    private val store = GroupRelayStore(relay, directory, identity)
    private val tally = GroupReadTally(reads, relay, directory, identity)

    private suspend fun hostedGroup(vararg members: String) {
        directory.seedGroup(GROUP, hostId = identity.peerId, members = members.toList())
    }

    private suspend fun spool(author: String, uuid: String = MESSAGE) {
        store.keep(
            Envelope.Text(
                senderId = author,
                messageId = uuid,
                sentAt = 1L,
                body = "anything",
                conversationId = GROUP,
            )
        )
    }

    @Test
    fun `a member's read is counted and the author named`() = runTest {
        hostedGroup("anna", "bob")
        spool(author = "anna")

        val counted = tally.record(GROUP, MESSAGE, reader = "bob")

        assertEquals("anna", counted?.author)
        assertEquals(1, counted?.readers)
        // Everyone but the author: Bob and the host. The host is not in its own member list,
        // and the author has been taken out, so the two cancel.
        assertEquals(2, counted?.members)
    }

    @Test
    fun `the same reader twice still counts once`() = runTest {
        // A member sends a receipt for everything unread every time it opens the conversation.
        hostedGroup("anna", "bob")
        spool(author = "anna")

        tally.record(GROUP, MESSAGE, reader = "bob")
        val second = tally.record(GROUP, MESSAGE, reader = "bob")

        assertEquals(1, second?.readers)
        assertEquals(1, reads.recorded.size)
    }

    @Test
    fun `two readers count twice`() = runTest {
        hostedGroup("anna", "bob")
        spool(author = identity.peerId)

        tally.record(GROUP, MESSAGE, reader = "anna")
        val second = tally.record(GROUP, MESSAGE, reader = "bob")

        assertEquals(2, second?.readers)
        assertEquals(identity.peerId, second?.author, "our own message, counted the same way")
    }

    @Test
    fun `a stranger's read is refused`() = runTest {
        // The same question the backlog asks: a conversation is not public, and the count is
        // about one. The reader is the link's own identity, so this is somebody really there.
        hostedGroup("anna", "bob")
        spool(author = "anna")

        assertNull(tally.record(GROUP, MESSAGE, reader = "mallory"))
        assertEquals(0, reads.recorded.size)
    }

    @Test
    fun `a group somebody else hosts is refused`() = runTest {
        // Only a host counts. Were this allowed, two phones would each tell the author a
        // different number.
        directory.seedGroup(GROUP, hostId = "anna", members = listOf("anna", "bob"))
        spool(author = "anna")

        assertNull(tally.record(GROUP, MESSAGE, reader = "bob"))
    }

    @Test
    fun `an author reading its own message is not counted`() = runTest {
        hostedGroup("anna", "bob")
        spool(author = "anna")

        assertNull(tally.record(GROUP, MESSAGE, reader = "anna"))
    }

    @Test
    fun `a message the host never held cannot be acknowledged`() = runTest {
        // There is nobody to tell: the author is read off the spool.
        hostedGroup("anna", "bob")

        assertNull(tally.record(GROUP, "never-seen", reader = "bob"))
    }

    // ---- bringing an author that was away up to date -------------------------------------

    @Test
    fun `an author is owed the count of a message read while it was away`() = runTest {
        hostedGroup("anna", "bob")
        spool(author = "anna")
        tally.record(GROUP, MESSAGE, reader = "bob")

        val owed = tally.countsOwedTo("anna").single()

        assertEquals(GROUP, owed.conversationId)
        assertEquals(MESSAGE, owed.messageUuid)
        assertEquals(1, owed.readers)
        assertEquals(2, owed.members)
    }

    @Test
    fun `nothing is owed for a message nobody has read`() = runTest {
        hostedGroup("anna", "bob")
        spool(author = "anna")

        assertEquals(emptyList(), tally.countsOwedTo("anna"))
    }

    @Test
    fun `an author is owed nothing for somebody else's message`() = runTest {
        hostedGroup("anna", "bob")
        spool(author = "anna")
        tally.record(GROUP, MESSAGE, reader = "bob")

        assertEquals(emptyList(), tally.countsOwedTo("bob"), "Bob read it - he did not write it")
    }

    @Test
    fun `a group we do not host owes nobody anything`() = runTest {
        // The spool is searched by author and knows nothing about which group it belongs to,
        // so the same four questions are asked again here.
        directory.seedGroup(GROUP, hostId = "somebody-else", members = listOf("anna", "bob"))
        spool(author = "anna")
        reads.keep(
            com.bluechat.data.db.GroupReadEntity(
                conversationId = GROUP, messageUuid = MESSAGE, readerId = "bob",
            )
        )

        assertEquals(emptyList(), tally.countsOwedTo("anna"))
    }

    @Test
    fun `somebody who has left the group is owed nothing`() = runTest {
        hostedGroup("bob")
        spool(author = "anna")
        reads.keep(
            com.bluechat.data.db.GroupReadEntity(
                conversationId = GROUP, messageUuid = MESSAGE, readerId = "bob",
            )
        )

        assertEquals(emptyList(), tally.countsOwedTo("anna"), "Anna is not a member")
    }

    @Test
    fun `only the most recent messages are brought up to date`() = runTest {
        // A reconnection should cost the same whether a group is a day or a year old.
        hostedGroup("anna", "bob")
        repeat(60) { n ->
            store.keep(
                Envelope.Text(
                    senderId = "anna",
                    messageId = "m$n",
                    sentAt = n.toLong(),
                    body = "anything",
                    conversationId = GROUP,
                )
            )
            tally.record(GROUP, "m$n", reader = "bob")
        }

        val owed = tally.countsOwedTo("anna")

        assertEquals(50, owed.size)
        assertEquals("m59", owed.first().messageUuid, "newest first")
    }

    private companion object {
        const val GROUP = "group-1"
        const val MESSAGE = "msg-1"
    }
}
