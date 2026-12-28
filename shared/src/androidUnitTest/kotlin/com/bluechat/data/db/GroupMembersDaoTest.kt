package com.bluechat.data.db

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The SQL behind adding people to a group (M4 §4.3), against a real database.
 *
 * The rule that matters is that only a host adds to its own group, and it lives in the query's
 * WHERE clause, so this is the only place it can be proved. The e2e tests exercise the
 * in-memory directory's copy of it instead.
 */
@RunWith(RobolectricTestRunner::class)
class GroupMembersDaoTest {

    private val db = Room.inMemoryDatabaseBuilder(
        ApplicationProvider.getApplicationContext(),
        ChatDatabase::class.java,
    ).build()

    private val dao = db.conversationDao()

    @After
    fun close() = db.close()

    @Test
    fun aHostMayAddToItsOwnGroup() = runTest {
        dao.create(group("g1", owner = "us"), members = listOf("anna"))

        assertTrue(dao.addMembersToGroupWeHost("g1", localPeerId = "us", members = listOf("bob"), joinedAt = 0))
        assertEquals(listOf("anna", "bob"), dao.membersOf("g1").sorted())
    }

    @Test
    fun nobodyElseMayAddToIt() = runTest {
        // A group somebody else hosts is not ours to change: only its owner names its members,
        // and a member that wrote itself in would be accepting its own group messages.
        dao.create(group("g1", owner = "anna"), members = listOf("anna"))

        assertFalse(dao.addMembersToGroupWeHost("g1", localPeerId = "us", members = listOf("bob"), joinedAt = 0))
        assertEquals(listOf("anna"), dao.membersOf("g1"))
    }

    @Test
    fun aTopicIsNotJoinedThroughThisDoor() = runTest {
        // A topic has no membership to grow: it is one person, and the second row would make
        // its messages acceptable from somebody who was never in it.
        dao.create(
            ConversationEntity("t1", kind = "Topic", ownerId = "us", createdAt = 1),
            members = listOf("anna"),
        )

        assertFalse(dao.addMembersToGroupWeHost("t1", localPeerId = "us", members = listOf("bob"), joinedAt = 0))
        assertEquals(listOf("anna"), dao.membersOf("t1"))
    }

    @Test
    fun addingToSomethingUnknownChangesNothing() = runTest {
        assertFalse(dao.addMembersToGroupWeHost("gone", localPeerId = "us", members = listOf("bob"), joinedAt = 0))
        assertTrue(dao.membersOf("gone").isEmpty())
    }

    @Test
    fun addingSomebodyAlreadyInIsNotAnError() = runTest {
        // A host re-sending an invite, or a second tap, must not double the membership: the
        // count is what a read receipt is measured against ("read by 1 of 2").
        dao.create(group("g1", owner = "us"), members = listOf("anna"))

        assertTrue(dao.addMembersToGroupWeHost("g1", localPeerId = "us", members = listOf("anna", "bob"), joinedAt = 0))
        assertEquals(listOf("anna", "bob"), dao.membersOf("g1").sorted())
    }

    @Test
    fun nobodyIsRemovedByAddingSomebody() = runTest {
        // Membership only grows here. Leaving is M6, and dropping a member would cost us
        // everything they had already said.
        dao.create(group("g1", owner = "us"), members = listOf("anna", "bob"))

        dao.addMembersToGroupWeHost("g1", localPeerId = "us", members = listOf("cara"), joinedAt = 0)

        assertEquals(listOf("anna", "bob", "cara"), dao.membersOf("g1").sorted())
    }

    private fun group(id: String, owner: String, title: String? = "Team") =
        ConversationEntity(id, kind = "Group", title = title, ownerId = owner, createdAt = 1)
}
