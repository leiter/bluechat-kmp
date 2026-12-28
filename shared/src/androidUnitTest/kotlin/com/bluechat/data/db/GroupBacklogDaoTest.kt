package com.bluechat.data.db

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.bluechat.data.repository.ConversationDirectoryImpl
import com.bluechat.domain.identity.LocalIdentity
import com.bluechat.domain.model.Contact
import com.bluechat.domain.model.PeerProtocol
import com.bluechat.domain.repository.PeerDirectory
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.assertEquals
import kotlin.test.fail

/**
 * A member added later is not given what was said before they joined (M6, decided 2026-12-28).
 *
 * The clamp is in `GroupRelayDao.since`'s SQL, so this runs the real query. Imitating it in a
 * fake would test the imitation -- and this is a privacy rule, which is the worst kind to
 * believe on the strength of a fake.
 */
private object HostIdentity : LocalIdentity {
    override val peerId = "host"
    override val fingerprint = "host"
    override fun sign(message: ByteArray) = ByteArray(64)
}

/**
 * Every peer announces `groups`, so D9's capability filter is not what this test measures.
 * Only `contactFor` is reached; the rest would be a bug in this test, so they say so rather
 * than quietly returning nothing.
 */
private object AnyPeerSupportsGroups : PeerDirectory {
    override suspend fun contactFor(peerId: String): Contact = Contact(
        contactId = peerId,
        announcedName = peerId,
        nickname = null,
        lastTransportId = peerId,
        firstSeenAt = 0,
        lastSeenAt = 0,
        isFavourite = false,
        isBlocked = false,
        protocol = PeerProtocol(1, setOf(PeerProtocol.GROUPS)),
    )

    override suspend fun remember(
        peerId: String, transportId: String, reachedAsServer: Boolean, displayName: String?,
    ) = fail("addToGroup should not be recording peers")
    override suspend fun recordProtocol(peerId: String, protocol: PeerProtocol) =
        fail("addToGroup should not be recording protocols")
    override fun observeConversationKey(transportId: String) = fail("not reached")
    override fun observeDisplayName(transportId: String) = fail("not reached")
    override suspend fun nameOf(peerId: String) = fail("not reached")
    override fun observeContact(id: String) = fail("not reached")
}

@RunWith(RobolectricTestRunner::class)
class GroupBacklogDaoTest {

    private val db = Room.inMemoryDatabaseBuilder(
        ApplicationProvider.getApplicationContext(),
        ChatDatabase::class.java,
    ).build()

    private val conversations = db.conversationDao()
    private val relay = db.groupRelayDao()

    @After
    fun tearDown() = db.close()

    private val group = "g"
    private val host = "host"
    private val oldTimer = "old-timer"
    private val newcomer = "newcomer"

    private suspend fun hostAGroup(members: List<String>) {
        conversations.create(
            ConversationEntity(
                conversationId = group,
                kind = "Group",
                title = "Group",
                ownerId = host,
                createdAt = 1_000,
            ),
            members,
        )
    }

    private suspend fun said(who: String, what: String, at: Long) {
        relay.keep(
            GroupRelayEntity(
                conversationId = group,
                senderId = who,
                messageUuid = what,
                sentAt = at,
                envelope = """{"kind":"text","body":"$what"}""",
            )
        )
    }

    private suspend fun backlogFor(who: String, since: Long = 0) =
        relay.since(group, since, who).map { it.messageUuid }

    @Test
    fun `a member added later is given nothing from before they joined`() = runTest {
        hostAGroup(listOf(oldTimer))
        said(oldTimer, "before", at = 2_000)
        conversations.addMembersToGroupWeHost(group, host, listOf(newcomer), joinedAt = 3_000)
        said(oldTimer, "after", at = 4_000)

        assertEquals(listOf("after"), backlogFor(newcomer), "only what was said once they were in it")
    }

    @Test
    fun `the member who was there all along still gets everything`() = runTest {
        // The clamp must not cost a founding member their history: `create` stamps them 0.
        hostAGroup(listOf(oldTimer))
        said(host, "first", at = 2_000)
        conversations.addMembersToGroupWeHost(group, host, listOf(newcomer), joinedAt = 3_000)
        said(host, "second", at = 4_000)

        assertEquals(listOf("first", "second"), backlogFor(oldTimer))
    }

    @Test
    fun `a message sent exactly when they joined is theirs`() = runTest {
        // `>=`, so the boundary belongs to the newcomer. An exact tie is far likelier than it
        // looks: adding somebody and announcing it happen in the same millisecond-ish moment.
        hostAGroup(listOf(oldTimer))
        conversations.addMembersToGroupWeHost(group, host, listOf(newcomer), joinedAt = 3_000)
        said(oldTimer, "on the dot", at = 3_000)

        assertEquals(listOf("on the dot"), backlogFor(newcomer))
    }

    @Test
    fun `a membership row with no join time behaves as it always did`() = runTest {
        // `COALESCE(..., 0)`: a row written before the column existed, or one whose member has
        // gone, must not silently empty somebody's catch-up.
        hostAGroup(listOf(oldTimer))
        // The *host* says it: a member's own messages are left out by a separate, older rule,
        // which first made this pass for the wrong reason.
        said(host, "old", at = 2_000)

        assertEquals(listOf("old"), backlogFor(oldTimer))
    }

    @Test
    fun `somebody not in the group gets nothing from this query either`() = runTest {
        // Belt and braces: the membership check lives in `GroupRelayStore`, but a stranger has
        // no join time, so `COALESCE` gives 0 -- which is why that check still has to exist.
        hostAGroup(listOf(oldTimer))
        said(host, "private", at = 2_000)

        assertEquals(
            listOf("private"), backlogFor("a-stranger"),
            "this query does NOT check membership -- GroupRelayStore does, and must keep doing it",
        )
    }

    @Test
    fun `the clamp is per member, not per group`() = runTest {
        hostAGroup(listOf(oldTimer))
        said(host, "one", at = 1_500)
        conversations.addMembersToGroupWeHost(group, host, listOf("second-wave"), joinedAt = 2_000)
        said(host, "two", at = 2_500)
        conversations.addMembersToGroupWeHost(group, host, listOf("third-wave"), joinedAt = 3_000)
        said(host, "three", at = 3_500)

        assertEquals(listOf("one", "two", "three"), backlogFor(oldTimer))
        assertEquals(listOf("two", "three"), backlogFor("second-wave"))
        assertEquals(listOf("three"), backlogFor("third-wave"))
    }

    @Test
    fun `the directory stamps a real join time, not zero`() = runTest {
        // The gap the DAO tests cannot see: `addMembersToGroupWeHost` takes `joinedAt` as an
        // argument, so every one of them would still pass if the caller handed it 0 -- and a 0
        // means "was here from the start", which is exactly the leak this rule is about. So
        // this goes through the real directory, with the real DAO underneath.
        val directory = ConversationDirectoryImpl(
            dao = conversations,
            peers = AnyPeerSupportsGroups,
            identity = HostIdentity,
        )
        conversations.create(
            ConversationEntity(
                conversationId = group, kind = "Group", title = "Group",
                ownerId = HostIdentity.peerId, createdAt = 1_000,
            ),
            listOf(oldTimer),
        )
        said(HostIdentity.peerId, "before", at = 2_000)

        directory.addToGroup(group, listOf(newcomer))
        said(HostIdentity.peerId, "after", at = Long.MAX_VALUE - 1)

        assertEquals(
            listOf("after"), backlogFor(newcomer),
            "a real clock, so what came before is withheld",
        )
    }

    @Test
    fun `a member's own messages are still left out`() = runTest {
        // The pre-existing rule, which the clamp must not disturb.
        hostAGroup(listOf(oldTimer))
        said(oldTimer, "mine", at = 2_000)
        said(host, "theirs", at = 2_100)

        assertEquals(listOf("theirs"), backlogFor(oldTimer))
    }
}
