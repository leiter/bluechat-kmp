package com.bluechat.data.db

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The SQL behind M4 §4.3, against a real database: who may name a conversation, and which
 * topics we owe a name to.
 *
 * The guard is in the query's WHERE clause, so this is the only place it can be proved.
 */
@RunWith(RobolectricTestRunner::class)
class TopicNamingDaoTest {

    private val db = Room.inMemoryDatabaseBuilder(
        ApplicationProvider.getApplicationContext(),
        ChatDatabase::class.java,
    ).build()

    private val dao = db.conversationDao()

    @After
    fun close() = db.close()

    @Test
    fun anOwnerMayNameItsOwnTopic() = runTest {
        dao.insertConversation(topic("t1", owner = "anna"))

        assertEquals(1, dao.nameTopicOwnedBy("t1", ownerId = "anna", title = "Holiday planning"))
        assertEquals("Holiday planning", dao.find("t1")?.title)
    }

    @Test
    fun nobodyElseMayRenameIt() = runTest {
        // The rule the trust rests on: an update names the sender's own conversation, so a
        // peer cannot rename one of ours or one belonging to a third party.
        dao.insertConversation(topic("t1", owner = "us", title = "Ours"))

        assertEquals(0, dao.nameTopicOwnedBy("t1", ownerId = "bob", title = "Theirs now"))
        assertEquals("Ours", dao.find("t1")?.title)
    }

    @Test
    fun aGroupIsNotRenamedThroughThisDoor() = runTest {
        // A group's name travels in its invite, and only from its host.
        dao.insertConversation(
            ConversationEntity("g1", kind = "Group", title = "Hiking", ownerId = "anna")
        )

        assertEquals(0, dao.nameTopicOwnedBy("g1", ownerId = "anna", title = "Not hiking"))
        assertEquals("Hiking", dao.find("g1")?.title)
    }

    @Test
    fun namingSomethingUnknownChangesNothing() = runTest {
        assertEquals(0, dao.nameTopicOwnedBy("never-heard-of-it", ownerId = "anna", title = "x"))
        assertNull(dao.find("never-heard-of-it"))
    }

    @Test
    fun ourTopicsWithSomebodyAreTheOnesWeOwe() = runTest {
        dao.create(topic("ours", owner = "us"), members = listOf("anna"))
        dao.create(topic("theirs", owner = "anna"), members = listOf("anna"))
        dao.create(topic("with-bob", owner = "us"), members = listOf("bob"))

        val owed = dao.topicsWeOwnWith(localPeerId = "us", peerId = "anna")

        assertEquals(listOf("ours"), owed.map { it.conversationId })
    }

    @Test
    fun aGroupIsNeverOnThatList() = runTest {
        // Groups are told about by their invite, which carries members too.
        dao.create(
            ConversationEntity("g1", kind = "Group", ownerId = "us"),
            members = listOf("anna"),
        )

        assertTrue(dao.topicsWeOwnWith(localPeerId = "us", peerId = "anna").isEmpty())
    }

    private fun topic(id: String, owner: String, title: String? = null) =
        ConversationEntity(id, kind = "Topic", title = title, ownerId = owner, createdAt = 1)
}
