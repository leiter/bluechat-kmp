package com.bluechat.data.db

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The real SQL of `observeSummaries`, against a real database.
 *
 * This is the project's first DAO test. The query was rewritten for M4 §4.5 with nothing but
 * Room's build-time validation and one look at a device behind it, and it is not a query whose
 * behaviour can be read off: it unions two sources, left-joins three tables and aggregates,
 * so a mistake shows up as a wrong *number* on a row that is still there.
 *
 * Room's Android builder needs a Context, hence Robolectric and `androidUnitTest`. The query
 * lives in commonMain and is the same one iOS runs.
 */
@RunWith(RobolectricTestRunner::class)
class ConversationDaoTest {

    private val db = Room.inMemoryDatabaseBuilder(
        ApplicationProvider.getApplicationContext(),
        ChatDatabase::class.java,
    ).build()

    private val conversations = db.conversationDao()
    private val messages = db.chatMessageDao()
    private val contacts = db.contactDao()

    @After
    fun close() = db.close()

    // ---- what the list is made of -------------------------------------------------------

    @Test
    fun aGroupWithNoMessagesIsStillOnTheList() = runTest {
        // The point of the §4.5 rewrite: a group you have just made has nothing in it, and
        // being invisible until the first message means no way to open it and send one.
        conversations.insertConversation(group("g1", title = "Hiking", createdAt = 500))

        val row = summaries().single()

        assertEquals("g1", row.conversationId)
        assertEquals("Hiking", row.title)
        assertEquals(500, row.lastMessageAt, "ordered by when it was made")
        assertNull(row.preview)
        assertEquals(0, row.unreadCount)
        assertFalse(row.previewIsFromLocalUser)
    }

    @Test
    fun anEmptyTopicIsOnTheListToo() = runTest {
        conversations.insertConversation(
            ConversationEntity("t1", kind = "Topic", title = "Lunch", createdAt = 7)
        )

        assertEquals(listOf("t1"), summaries().map { it.conversationId })
    }

    @Test
    fun aDirectChatWithNoMessagesIsNotOnTheList() = runTest {
        // Its row is created lazily by a flag, so muting somebody you have never spoken to
        // must not conjure a thread.
        conversations.insertConversation(ConversationEntity("peer-1", isMuted = true))

        assertTrue(summaries().isEmpty())
    }

    @Test
    fun aDirectChatAppearsOnceItHasAMessage() = runTest {
        messages.insert(message("peer-1", "hello", timestamp = 10))

        assertEquals(listOf("peer-1"), summaries().map { it.conversationId })
    }

    // ---- the numbers on a row ------------------------------------------------------------

    @Test
    fun unreadCountsOnlyWhatCameInAndWasNotRead() = runTest {
        messages.insert(message("peer-1", "theirs, unread", timestamp = 1))
        messages.insert(message("peer-1", "theirs, read", timestamp = 2, readAt = 99))
        messages.insert(message("peer-1", "ours", timestamp = 3, fromLocalUser = true))

        assertEquals(1, summaries().single().unreadCount)
    }

    @Test
    fun thePreviewIsTheLatestMessageAndSaysWhoseItIs() = runTest {
        messages.insert(message("peer-1", "older", timestamp = 1))
        messages.insert(message("peer-1", "newest", timestamp = 5, fromLocalUser = true))

        val row = summaries().single()

        assertEquals("newest", row.preview)
        assertTrue(row.previewIsFromLocalUser)
        assertEquals(5, row.lastMessageAt)
    }

    @Test
    fun twoMessagesInOneMillisecondAreBrokenByInsertionOrder() = runTest {
        // A phone's clock has milliseconds, and two messages can share one.
        messages.insert(message("peer-1", "first", timestamp = 7))
        messages.insert(message("peer-1", "second", timestamp = 7))

        assertEquals("second", summaries().single().preview)
    }

    // ---- joining the right contact ---------------------------------------------------------

    @Test
    fun aTopicTakesItsAddressFromItsOtherMember() = runTest {
        contacts.upsertAll(listOf(contact("anna", address = "AA:BB")))
        conversations.insertConversation(ConversationEntity("t1", kind = "Topic", createdAt = 1))
        conversations.insertMembers(listOf(ConversationMemberEntity("t1", "anna")))
        messages.insert(message("t1", "hello", timestamp = 2))

        val row = summaries().single()

        assertEquals("anna", row.contactId)
        assertEquals("AA:BB", row.peerTransportId)
    }

    @Test
    fun aTopicWithSeveralMembersIsOneRowAndCountsItsMessagesOnce() = runTest {
        // The member join is a LIMIT 1 subquery precisely so a member list cannot multiply
        // the rows the aggregates run over. Joining the table directly would double every
        // unread count here, and show the conversation twice.
        contacts.upsertAll(listOf(contact("anna", address = "AA:BB")))
        contacts.upsertAll(listOf(contact("bob", address = "CC:DD")))
        conversations.insertConversation(ConversationEntity("t1", kind = "Topic", createdAt = 1))
        conversations.insertMembers(
            listOf(ConversationMemberEntity("t1", "anna"), ConversationMemberEntity("t1", "bob")),
        )
        messages.insert(message("t1", "one", timestamp = 2))
        messages.insert(message("t1", "two", timestamp = 3))

        val row = summaries().single()

        assertEquals(2, row.unreadCount)
        assertEquals("two", row.preview)
    }

    @Test
    fun aGroupIsReachedThroughItsHost() = runTest {
        contacts.upsertAll(listOf(contact("host-peer", address = "EE:FF")))
        conversations.insertConversation(group("g1", owner = "host-peer", createdAt = 1))
        conversations.insertMembers(listOf(ConversationMemberEntity("g1", "someone-else")))

        val row = summaries().single()

        assertEquals("host-peer", row.ownerId)
        assertEquals("EE:FF", row.peerTransportId, "the host's address, not a member's")
    }

    @Test
    fun aGroupWeHostHasNoContactAndIsStillListed() = runTest {
        // We are in nobody's contacts, so the join finds nothing -- which is right, a host
        // dials no one. The row must survive it.
        conversations.insertConversation(group("g1", owner = "me", title = "Team", createdAt = 3))

        val row = summaries().single()

        assertEquals("g1", row.conversationId)
        assertEquals("Team", row.title)
        assertNull(row.contactId)
        assertNull(row.peerTransportId)
    }

    // ---- ordering --------------------------------------------------------------------------

    @Test
    fun pinnedComeFirstThenTheMostRecent() = runTest {
        messages.insert(message("old", "a", timestamp = 1))
        messages.insert(message("recent", "b", timestamp = 100))
        conversations.insertConversation(ConversationEntity("old", isPinned = true))

        assertEquals(listOf("old", "recent"), summaries().map { it.conversationId })
    }

    @Test
    fun anEmptyGroupTakesItsPlaceByWhenItWasMade() = runTest {
        messages.insert(message("peer-1", "a", timestamp = 50))
        conversations.insertConversation(group("newer", createdAt = 80))
        conversations.insertConversation(group("older", createdAt = 10))

        assertEquals(listOf("newer", "peer-1", "older"), summaries().map { it.conversationId })
    }

    @Test
    fun archivedConversationsAreReturnedAndFlagged() = runTest {
        // One query serves the main list and the archive view; the filtering is done above it.
        messages.insert(message("peer-1", "a", timestamp = 1))
        conversations.insertConversation(ConversationEntity("peer-1", isArchived = true))

        assertTrue(summaries().single().isArchived)
    }

    // ---- the catch-up watermark (D3) -----------------------------------------------------

    @Test
    fun theWatermarkOnlyEverMovesForward() = runTest {
        // A message that arrives late must not make the host repeat everything after it. The
        // rule is written twice -- here in SQL and again in the in-memory fake -- and until
        // now only the fake was tested.
        conversations.insertConversation(group("g1", owner = "host", createdAt = 1))

        conversations.advanceSyncedUpTo("g1", 100)
        conversations.advanceSyncedUpTo("g1", 40)

        assertEquals(100, conversations.groupsToCatchUpOn("me").single().syncedUpTo)
    }

    @Test
    fun theWatermarkMovesWhenTheMessageIsNewer() = runTest {
        conversations.insertConversation(group("g1", owner = "host", createdAt = 1))

        conversations.advanceSyncedUpTo("g1", 40)
        conversations.advanceSyncedUpTo("g1", 100)

        assertEquals(100, conversations.groupsToCatchUpOn("me").single().syncedUpTo)
    }

    @Test
    fun weDoNotAskOurselvesForAGroupWeHost() = runTest {
        conversations.insertConversation(group("ours", owner = "me", createdAt = 1))
        conversations.insertConversation(group("theirs", owner = "host", createdAt = 1))

        assertEquals(
            listOf("theirs"),
            conversations.groupsToCatchUpOn("me").map { it.conversationId },
        )
    }

    // ---- helpers -----------------------------------------------------------------------------

    private suspend fun summaries() = conversations.observeSummaries().first()

    private fun group(id: String, owner: String? = null, title: String? = null, createdAt: Long = 0) =
        ConversationEntity(id, kind = "Group", title = title, ownerId = owner, createdAt = createdAt)

    private fun message(
        conversationId: String,
        text: String,
        timestamp: Long,
        fromLocalUser: Boolean = false,
        readAt: Long? = null,
    ) = ChatMessageEntity(
        conversationId = conversationId,
        message = text,
        isFromLocalUser = fromLocalUser,
        timestamp = timestamp,
        readAt = readAt,
        senderId = if (fromLocalUser) null else "them",
        messageUuid = "$conversationId-$text-$timestamp",
    )

    private fun contact(id: String, address: String) = ContactEntity(
        contactId = id,
        announcedName = id,
        nickname = null,
        lastTransportId = address,
        firstSeenAt = 0,
        lastSeenAt = 0,
        isFavourite = false,
        isBlocked = false,
    )
}
