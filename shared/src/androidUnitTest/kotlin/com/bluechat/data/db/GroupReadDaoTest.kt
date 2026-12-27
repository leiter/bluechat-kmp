package com.bluechat.data.db

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * `countsFor`, the query that brings an author up to date (M4 §4.4 step 4), against the real
 * database.
 *
 * It joins the spool to the tally, so it is written twice -- here in SQL and again in
 * `InMemoryGroupReadDao` for the e2e tests. The watermark taught that only testing the fake
 * leaves the real one unproven.
 */
@RunWith(RobolectricTestRunner::class)
class GroupReadDaoTest {

    private val db = Room.inMemoryDatabaseBuilder(
        ApplicationProvider.getApplicationContext(),
        ChatDatabase::class.java,
    ).build()

    private val reads = db.groupReadDao()
    private val relay = db.groupRelayDao()

    @After
    fun close() = db.close()

    @Test
    fun anAuthorsReadMessagesComeBackWithTheirCounts() = runTest {
        spool("g1", author = "anna", uuid = "m1", sentAt = 1)
        read("g1", "m1", reader = "bob")
        read("g1", "m1", reader = "carol")

        val row = reads.countsFor("anna", limit = 50).single()

        assertEquals("g1", row.conversationId)
        assertEquals("m1", row.messageUuid)
        assertEquals(2, row.readers)
    }

    @Test
    fun aMessageNobodyHasReadIsNotReturned() = runTest {
        spool("g1", author = "anna", uuid = "m1", sentAt = 1)
        spool("g1", author = "anna", uuid = "m2", sentAt = 2)
        read("g1", "m2", reader = "bob")

        assertEquals(listOf("m2"), reads.countsFor("anna", limit = 50).map { it.messageUuid })
    }

    @Test
    fun somebodyElsesMessageIsNotReturned() = runTest {
        spool("g1", author = "bob", uuid = "m1", sentAt = 1)
        read("g1", "m1", reader = "anna")

        assertTrue(reads.countsFor("anna", limit = 50).isEmpty())
    }

    @Test
    fun theNewestComeFirstAndTheLimitHolds() = runTest {
        repeat(5) { n ->
            spool("g1", author = "anna", uuid = "m$n", sentAt = n.toLong())
            read("g1", "m$n", reader = "bob")
        }

        val rows = reads.countsFor("anna", limit = 3)

        assertEquals(listOf("m4", "m3", "m2"), rows.map { it.messageUuid })
    }

    @Test
    fun oneRowPerMessageHoweverManyReaders() = runTest {
        // The join could otherwise return a row per reader, and the caller sends one envelope
        // per row.
        spool("g1", author = "anna", uuid = "m1", sentAt = 1)
        read("g1", "m1", reader = "bob")
        read("g1", "m1", reader = "carol")
        read("g1", "m1", reader = "dave")

        assertEquals(1, reads.countsFor("anna", limit = 50).size)
    }

    @Test
    fun messagesInDifferentGroupsAreBothReturned() = runTest {
        spool("g1", author = "anna", uuid = "m1", sentAt = 1)
        spool("g2", author = "anna", uuid = "m2", sentAt = 2)
        read("g1", "m1", reader = "bob")
        read("g2", "m2", reader = "bob")

        assertEquals(
            listOf("g2", "g1"),
            reads.countsFor("anna", limit = 50).map { it.conversationId },
        )
    }

    private suspend fun spool(conversationId: String, author: String, uuid: String, sentAt: Long) =
        relay.keep(
            GroupRelayEntity(
                conversationId = conversationId,
                senderId = author,
                messageUuid = uuid,
                sentAt = sentAt,
                envelope = "{}",
            )
        )

    private suspend fun read(conversationId: String, uuid: String, reader: String) =
        reads.keep(GroupReadEntity(conversationId = conversationId, messageUuid = uuid, readerId = reader))
}
