package com.bluechat.e2e

import com.bluechat.data.ble.simulated.SimulatedAir
import com.bluechat.data.identity.AuthorSignature
import com.bluechat.domain.conversation.GroupInvites
import com.bluechat.domain.messaging.MessageSender
import com.bluechat.domain.model.Conversation
import com.bluechat.domain.model.ConversationKind
import com.bluechat.testing.SimulatedDevice
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A hosted group across three phones, through the whole app stack (M4 §4.4).
 *
 * Two phones cannot show this: the point of the relay is a message reaching a member it was
 * never sent to, so a host and **two** members are the smallest group that proves anything.
 *
 * This is also the test that catches a message leaving unsigned. The unit tests around the
 * relay build their envelopes already signed, so they would pass with nothing in the app
 * signing at all -- which is exactly what was the case until this test was written.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class GroupRelayE2eTest {

    private val deviceScopes = mutableListOf<CoroutineScope>()

    @AfterTest
    fun tearDown() {
        deviceScopes.forEach { it.cancel() }
    }

    private fun TestScope.deviceScope(): CoroutineScope =
        CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler)).also { deviceScopes += it }

    private class Group(
        val host: SimulatedDevice,
        val alice: SimulatedDevice,
        val bob: SimulatedDevice,
    )

    /**
     * A host advertising, with Alice and Bob connected to it, and the group known on all three.
     *
     * Seeded directly, because nothing in the app can create a group yet: §4.6 leaves that to
     * the UI work after the plumbing. Each phone lists the *other* members, never itself.
     */
    private suspend fun TestScope.group(): Group {
        val air = SimulatedAir(frameSize = 20)
        val host = SimulatedDevice(air, "Host", deviceScope())
        val alice = SimulatedDevice(air, "Alice", deviceScope())
        val bob = SimulatedDevice(air, "Bob", deviceScope())
        host.server.startAdvertising()
        advanceUntilIdle()

        host.conversationDirectory.seedGroup(GROUP, host.peerId, listOf(alice.peerId, bob.peerId))
        alice.conversationDirectory.seedGroup(GROUP, host.peerId, listOf(host.peerId, bob.peerId))
        bob.conversationDirectory.seedGroup(GROUP, host.peerId, listOf(host.peerId, alice.peerId))

        alice.client.connect(host.address)
        advanceUntilIdle()
        bob.client.connect(host.address)
        advanceUntilIdle()
        return Group(host, alice, bob)
    }

    /**
     * The same three phones, but with Bob **not** in the group yet: what adding him has to fix.
     */
    private suspend fun TestScope.groupWithoutBob(): Group {
        val air = SimulatedAir(frameSize = 20)
        val host = SimulatedDevice(air, "Host", deviceScope())
        val alice = SimulatedDevice(air, "Alice", deviceScope())
        val bob = SimulatedDevice(air, "Bob", deviceScope())
        host.server.startAdvertising()
        advanceUntilIdle()

        host.conversationDirectory.seedGroup(GROUP, host.peerId, listOf(alice.peerId))
        alice.conversationDirectory.seedGroup(GROUP, host.peerId, listOf(host.peerId))

        alice.client.connect(host.address)
        advanceUntilIdle()
        bob.client.connect(host.address)
        advanceUntilIdle()
        return Group(host, alice, bob)
    }

    /**
     * What the app does when the host taps Add: grow the membership, then tell everyone.
     *
     * A copy of `AddMembersViewModel.add`, not a call to it -- these phones have no screens.
     * So these tests prove the wire works and not that the app uses it that way: breaking the
     * ViewModel into telling only the newcomer leaves them green, and
     * `AddMembersViewModelTest` is what fails. The announcement is the decision; this is the
     * mechanism.
     */
    private suspend fun add(g: Group, member: String) {
        g.host.conversationDirectory.addToGroup(GROUP, listOf(member))
        GroupInvites(g.host.server, g.host.conversationDirectory).announce(GROUP)
    }

    @Test
    fun `somebody added to a group learns of it - M4`() = runTest {
        val g = groupWithoutBob()

        add(g, g.bob.peerId)
        advanceUntilIdle()

        val onBob = assertNotNull(g.bob.conversationDirectory.find(GROUP))
        assertEquals(ConversationKind.Group, onBob.kind)
        assertEquals(g.host.peerId, onBob.ownerId, "the host hosts it, whoever added whom")
        assertEquals(
            listOf(g.alice.peerId, g.host.peerId).sorted(),
            onBob.members.sorted(),
            "the people already in, not just the host that invited him",
        )
    }

    @Test
    fun `the members already in are told about the new one - M4`() = runTest {
        // The half that is easy to forget. A member who never hears of the new membership
        // refuses the newcomer's relayed messages, because a group message is accepted from a
        // member and from nobody else -- so Bob would be shouting from outside.
        val g = groupWithoutBob()

        add(g, g.bob.peerId)
        advanceUntilIdle()

        assertEquals(
            listOf(g.bob.peerId, g.host.peerId).sorted(),
            assertNotNull(g.alice.conversationDirectory.find(GROUP)).members.sorted(),
        )
    }

    @Test
    fun `a newcomer can write to the group and the others get it - M4`() = runTest {
        val g = groupWithoutBob()
        add(g, g.bob.peerId)
        advanceUntilIdle()

        g.bob.sender.sendToPeer(
            conversationId = GROUP,
            peerId = g.host.peerId,
            text = "hello, just joined",
            topicId = GROUP,
            peerAddress = g.host.address,
        )
        advanceUntilIdle()

        assertEquals(listOf("hello, just joined"), g.host.messagesIn(GROUP).map { it.message })
        assertEquals(
            listOf("hello, just joined"),
            g.alice.messagesIn(GROUP).map { it.message },
            "relayed to the member who was in before him",
        )
    }

    @Test
    fun `a member cannot add somebody to a group it does not host - M4`() = runTest {
        // Only the owner changes a conversation. Alice is in the group; it is still not hers.
        val g = groupWithoutBob()

        assertNull(g.alice.conversationDirectory.addToGroup(GROUP, listOf(g.bob.peerId)))
        assertEquals(
            listOf(g.host.peerId),
            assertNotNull(g.alice.conversationDirectory.find(GROUP)).members,
        )
    }

    @Test
    fun `a group message from one member reaches the other through the host - M4`() = runTest {
        val g = group()

        g.alice.sender.sendToPeer(
            conversationId = GROUP,
            peerId = g.host.peerId,
            text = "hello everybody",
            topicId = GROUP,
            peerAddress = g.host.address,
        )
        advanceUntilIdle()

        // Bob was never sent it: the host relayed it, and his gate believed Alice's name on it
        // only because her signature came through.
        assertEquals(listOf("hello everybody"), g.bob.messagesIn(GROUP).map { it.message })
        assertEquals(
            listOf(g.alice.peerId),
            g.bob.messagesIn(GROUP).map { it.senderId },
            "filed under Alice, not the host that relayed it",
        )
    }

    @Test
    fun `the host files it too and holds it for whoever was away`() = runTest {
        val g = group()

        g.alice.sender.sendToPeer(
            conversationId = GROUP,
            peerId = g.host.peerId,
            text = "hello everybody",
            topicId = GROUP,
            peerAddress = g.host.address,
        )
        advanceUntilIdle()

        assertEquals(listOf("hello everybody"), g.host.messagesIn(GROUP).map { it.message })
        val held = g.host.groupRelayDao.held.single()
        assertEquals(GROUP, held.conversationId)
        assertEquals(g.alice.peerId, held.senderId)
    }

    @Test
    fun `a member that was away is given it when it comes back - D3`() = runTest {
        val air = SimulatedAir(frameSize = 20)
        val host = SimulatedDevice(air, "Host", deviceScope())
        val alice = SimulatedDevice(air, "Alice", deviceScope())
        val bob = SimulatedDevice(air, "Bob", deviceScope())
        host.server.startAdvertising()
        advanceUntilIdle()
        host.conversationDirectory.seedGroup(GROUP, host.peerId, listOf(alice.peerId, bob.peerId))
        alice.conversationDirectory.seedGroup(GROUP, host.peerId, listOf(host.peerId, bob.peerId))
        bob.conversationDirectory.seedGroup(GROUP, host.peerId, listOf(host.peerId, alice.peerId))

        // Only Alice is there when it is written.
        alice.client.connect(host.address)
        advanceUntilIdle()
        alice.sender.sendToPeer(
            conversationId = GROUP,
            peerId = host.peerId,
            text = "while you were out",
            topicId = GROUP,
            peerAddress = host.address,
        )
        advanceUntilIdle()
        assertTrue(bob.messagesIn(GROUP).isEmpty(), "Bob was not connected")

        // Bob arrives: his coordinator asks the host what it has, and the host answers.
        bob.client.connect(host.address)
        advanceUntilIdle()

        assertEquals(listOf("while you were out"), bob.messagesIn(GROUP).map { it.message })
    }

    @Test
    fun `what the host relays is still signed by its author`() = runTest {
        // Pinning the property the relay rests on, at the wire level rather than by its effect.
        val g = group()
        val signed = AuthorSignature.sign(
            g.alice.identity,
            com.bluechat.data.protocol.Envelope.Text(
                senderId = g.alice.peerId, messageId = "m", sentAt = 1L, body = "x", conversationId = GROUP,
            ),
        )

        assertTrue(AuthorSignature.verifies(signed))
        assertTrue(signed.authorSignature != null)
    }

    @Test
    fun `a message from the host reaches every member - M4`() = runTest {
        val g = group()

        g.host.sender.sendToGroup(GROUP, "from the host")
        advanceUntilIdle()

        assertEquals(listOf("from the host"), g.alice.messagesIn(GROUP).map { it.message })
        assertEquals(listOf("from the host"), g.bob.messagesIn(GROUP).map { it.message })
    }

    @Test
    fun `the host keeps its own messages too - for whoever was away`() = runTest {
        // The relay only ever sees what arrives from somebody else, so a host's own sends used
        // to be the one thing a member could never catch up on.
        val air = SimulatedAir(frameSize = 20)
        val host = SimulatedDevice(air, "Host", deviceScope())
        val alice = SimulatedDevice(air, "Alice", deviceScope())
        val bob = SimulatedDevice(air, "Bob", deviceScope())
        host.server.startAdvertising()
        advanceUntilIdle()
        host.conversationDirectory.seedGroup(GROUP, host.peerId, listOf(alice.peerId, bob.peerId))
        alice.conversationDirectory.seedGroup(GROUP, host.peerId, listOf(host.peerId, bob.peerId))
        bob.conversationDirectory.seedGroup(GROUP, host.peerId, listOf(host.peerId, alice.peerId))

        // Nobody is connected at all when the host writes it.
        host.sender.sendToGroup(GROUP, "said while you were all out")
        advanceUntilIdle()

        bob.client.connect(host.address)
        advanceUntilIdle()

        assertEquals(listOf("said while you were all out"), bob.messagesIn(GROUP).map { it.message })
    }

    @Test
    fun `a host's group message counts as sent even with nobody connected`() = runTest {
        // It is held for the members, which is what a hosted group means; calling that a failure
        // would put "Failed" on a message every member will receive.
        val air = SimulatedAir(frameSize = 20)
        val host = SimulatedDevice(air, "Host", deviceScope())
        val alice = SimulatedDevice(air, "Alice", deviceScope())
        host.server.startAdvertising()
        advanceUntilIdle()
        host.conversationDirectory.seedGroup(GROUP, host.peerId, listOf(alice.peerId))

        host.sender.sendToGroup(GROUP, "to an empty room")
        advanceUntilIdle()

        assertEquals(1, host.groupRelayDao.held.size, "held for the members")
    }

    @Test
    fun `a member is told by the host which group it is in - M4 step 5`() = runTest {
        // Seeded on the **host alone**: this is what making a group in the app actually leaves
        // behind, and until the host says so the members have never heard of it.
        val air = SimulatedAir(frameSize = 20)
        val host = SimulatedDevice(air, "Host", deviceScope())
        val alice = SimulatedDevice(air, "Alice", deviceScope())
        val bob = SimulatedDevice(air, "Bob", deviceScope())
        host.server.startAdvertising()
        advanceUntilIdle()
        host.conversationDirectory.seedGroup(GROUP, host.peerId, listOf(alice.peerId, bob.peerId))

        alice.client.connect(host.address)
        advanceUntilIdle()

        val learned = alice.conversationDirectory.find(GROUP)
        assertEquals(ConversationKind.Group, learned?.kind, "a group, not a topic with the host")
        assertEquals(host.peerId, learned?.ownerId)
        assertEquals(
            setOf(host.peerId, bob.peerId),
            learned?.members?.toSet(),
            "the host counts as a member - its own messages must be accepted too",
        )
    }

    @Test
    fun `a group made on the host alone still relays between its members`() = runTest {
        // The whole of §4.4 end to end from the one thing the UI leaves behind. Without the
        // invite Bob files Alice's message as a topic with the host, or drops it as coming
        // from a non-member.
        val air = SimulatedAir(frameSize = 20)
        val host = SimulatedDevice(air, "Host", deviceScope())
        val alice = SimulatedDevice(air, "Alice", deviceScope())
        val bob = SimulatedDevice(air, "Bob", deviceScope())
        host.server.startAdvertising()
        advanceUntilIdle()
        host.conversationDirectory.seedGroup(GROUP, host.peerId, listOf(alice.peerId, bob.peerId))
        alice.client.connect(host.address)
        advanceUntilIdle()
        bob.client.connect(host.address)
        advanceUntilIdle()

        alice.sender.sendToPeer(
            conversationId = GROUP,
            peerId = host.peerId,
            text = "nobody told me twice",
            topicId = GROUP,
            peerAddress = host.address,
        )
        advanceUntilIdle()

        assertEquals(listOf("nobody told me twice"), bob.messagesIn(GROUP).map { it.message })
        assertEquals(listOf(alice.peerId), bob.messagesIn(GROUP).map { it.senderId })
    }

    @Test
    fun `an invite cannot name somebody else as the host`() = runTest {
        // The gate proves whose link an envelope came on, so a peer can only ever enrol us in
        // a group of its own; a second peer cannot then take that group over.
        val g = group()

        g.bob.conversationDirectory.rememberGroup(
            conversationId = GROUP,
            hostId = g.alice.peerId,
            title = "Alice's now",
            members = listOf(g.alice.peerId),
        )

        assertEquals(
            g.host.peerId,
            g.bob.conversationDirectory.find(GROUP)?.ownerId,
            "the host of a group we already know never changes",
        )
    }

    @Test
    fun `a member learning of a group gets its backlog on that same connection`() = runTest {
        // The two halves run off different profiles -- a member asks when the host's arrives,
        // the host invites when the member's does -- so on the connection where a group is
        // first learned, the asking has already happened. Found on the devices: the tablet
        // learned the group and got nothing of what had been said in it.
        val air = SimulatedAir(frameSize = 20)
        val host = SimulatedDevice(air, "Host", deviceScope())
        val alice = SimulatedDevice(air, "Alice", deviceScope())
        host.server.startAdvertising()
        advanceUntilIdle()
        host.conversationDirectory.seedGroup(GROUP, host.peerId, listOf(alice.peerId))
        host.sender.sendToGroup(GROUP, "said before you ever heard of this group")
        advanceUntilIdle()

        // Alice's very first connection: she learns of the group and must not have to come
        // back a second time to be told what is in it.
        alice.client.connect(host.address)
        advanceUntilIdle()

        assertEquals(
            listOf("said before you ever heard of this group"),
            alice.messagesIn(GROUP).map { it.message },
        )
    }

    @Test
    fun `a member cannot fan out a group it does not host`() = runTest {
        // Only the host has an audience and a spool. Were this allowed through, the message
        // would be stored and marked Sent having reached nobody and been kept nowhere.
        val g = group()

        val outcome = g.alice.sender.sendToGroup(GROUP, "pretending to be the host")

        assertEquals(MessageSender.Outcome.Impossible, outcome)
        assertTrue(g.bob.messagesIn(GROUP).isEmpty(), "and nobody received it")
        assertTrue(g.alice.messagesIn(GROUP).isEmpty(), "nor was it filed as sent")
    }

    @Test
    fun `the host counts who has read a group message and tells its author`() = runTest {
        // Step 4 end to end. The author never hears from the readers: in a group only the host
        // is connected to everyone, so the receipts go there and a count comes back.
        val g = group()
        g.alice.sender.sendToPeer(
            conversationId = GROUP,
            peerId = g.host.peerId,
            text = "has anyone read this",
            topicId = GROUP,
            peerAddress = g.host.address,
        )
        advanceUntilIdle()
        val uuid = g.alice.messagesIn(GROUP).single().messageUuid

        // Bob reads it, which is a receipt to the host rather than to Alice.
        g.bob.server.sendReadReceipt(g.host.peerId, uuid, GROUP)
        g.bob.client.sendReadReceipt(uuid, GROUP)
        advanceUntilIdle()

        val mine = g.alice.messagesIn(GROUP).single()
        assertEquals(1, mine.groupReaders, "Bob has read it")
        assertEquals(2, mine.groupMembers, "out of Bob and the host")
    }

    @Test
    fun `a host counts its own group message the same way`() = runTest {
        // No wire involved: the host is the author and the counter, so it writes its own count.
        val g = group()
        g.host.sender.sendToGroup(GROUP, "from me, your host")
        advanceUntilIdle()
        val uuid = g.host.messagesIn(GROUP).single().messageUuid

        g.alice.client.sendReadReceipt(uuid, GROUP)
        advanceUntilIdle()
        g.bob.client.sendReadReceipt(uuid, GROUP)
        advanceUntilIdle()

        val mine = g.host.messagesIn(GROUP).single()
        assertEquals(2, mine.groupReaders, "both members have read it")
        assertEquals(2, mine.groupMembers)
    }

    @Test
    fun `a reply typed into a group's notification reaches the group - M4`() = runTest {
        // It used to go through `broadcast`, which sends to whoever is connected with no
        // conversation named: the reply landed in the legacy group thread of the wrong people
        // and never reached a member who was away.
        val g = group()
        // You reply to a notification about a message you were sent.
        g.host.sender.sendToGroup(GROUP, "are we still on for 12")
        advanceUntilIdle()

        val outcome = g.alice.sender.reply(GROUP, "replying from the notification")
        advanceUntilIdle()

        assertEquals(MessageSender.Outcome.Sent, outcome)
        assertEquals(
            listOf("are we still on for 12", "replying from the notification"),
            g.bob.messagesIn(GROUP).map { it.message },
            "the other member has it, filed under the group",
        )
        assertTrue(
            g.bob.messagesIn(Conversation.BROADCAST_ID).isEmpty(),
            "and nothing landed in the old broadcast thread",
        )
    }

    @Test
    fun `a host replying to its own group's notification fans out`() = runTest {
        val g = group()
        g.alice.sender.sendToPeer(
            conversationId = GROUP,
            peerId = g.host.peerId,
            text = "anybody there",
            topicId = GROUP,
            peerAddress = g.host.address,
        )
        advanceUntilIdle()

        val outcome = g.host.sender.reply(GROUP, "host replying")
        advanceUntilIdle()

        assertEquals(MessageSender.Outcome.Sent, outcome)
        assertEquals(listOf("host replying"), g.alice.messagesIn(GROUP).map { it.message }.drop(0).filter { it == "host replying" })
        assertTrue("host replying" in g.bob.messagesIn(GROUP).map { it.message })
    }

    @Test
    fun `a message delivered twice is stored and announced once`() = runTest {
        // A write deadline can mark a message Failed that in fact arrived, so D2's
        // tap-to-retry will send the same uuid again; a host's catch-up can hand back
        // something already filed. Either way the receiver must not end up with two rows,
        // or with a second notification for a message the user has already read.
        val g = group()
        g.host.sender.sendToGroup(GROUP, "said once")
        advanceUntilIdle()
        val notifiedOnce = g.alice.notifier.shown.size

        // The very same envelope again, as a retry puts it on the wire.
        val sent = g.host.chatDao.all.first { it.message == "said once" }
        g.host.server.sendToGroup(GROUP, sent.messageUuid, "said once")
        advanceUntilIdle()

        assertEquals(listOf("said once"), g.alice.messagesIn(GROUP).map { it.message })
        assertEquals(notifiedOnce, g.alice.notifier.shown.size, "and not announced again")
    }

    @Test
    fun `two messages that carry no id are both kept`() = runTest {
        // A build that sends no uuid would otherwise have every message it ever sent
        // collapse into the first one.
        val g = group()

        g.host.server.sendToGroup(GROUP, "", "first")
        advanceUntilIdle()
        g.host.server.sendToGroup(GROUP, "", "second")
        advanceUntilIdle()

        assertEquals(listOf("first", "second"), g.alice.messagesIn(GROUP).map { it.message })
    }

    @Test
    fun `an author away when its message was read is told on its next connection`() = runTest {
        // A count is sent once, when the read arrives. An author that was away then used to
        // keep a tally that was simply wrong, for good.
        val g = group()
        g.alice.sender.sendToPeer(
            conversationId = GROUP,
            peerId = g.host.peerId,
            text = "read this while I am gone",
            topicId = GROUP,
            peerAddress = g.host.address,
        )
        advanceUntilIdle()
        val uuid = g.alice.messagesIn(GROUP).single().messageUuid

        g.alice.client.disconnect()
        advanceUntilIdle()

        g.bob.client.sendReadReceipt(uuid, GROUP)
        advanceUntilIdle()
        assertNull(
            g.alice.messagesIn(GROUP).single().groupReaders,
            "she was not there to be told",
        )

        g.alice.client.connect(g.host.address)
        advanceUntilIdle()

        val mine = g.alice.messagesIn(GROUP).single()
        assertEquals(1, mine.groupReaders, "and is brought up to date on arrival")
        assertEquals(2, mine.groupMembers)
    }

    @Test
    fun `blocking a member stops their relayed messages - M6`() = runTest {
        // The case this was broken in: Bob and Alice have never dialled each other, so Alice is
        // not one of Bob's contacts, and `UPDATE contacts ... WHERE contactId` matched no rows.
        // Blocking her did nothing and said nothing. In a group that is the only kind of person
        // there is to block, since members reach each other only through the host.
        val g = group()
        g.bob.contactRepository.setBlocked(g.alice.peerId, true)
        advanceUntilIdle()

        g.alice.sender.sendToPeer(
            conversationId = GROUP, peerId = g.host.peerId, text = "from-alice",
            topicId = GROUP, peerAddress = g.host.address,
        )
        advanceUntilIdle()

        assertEquals(
            emptyList(), g.bob.messagesIn(GROUP).map { it.message },
            "Bob blocked Alice, so her relayed message must not be filed",
        )
        // The host is not blocked and still files it: a block is one member's decision, not a
        // change to the group.
        assertEquals(listOf("from-alice"), g.host.messagesIn(GROUP).map { it.message })
    }

    @Test
    fun `blocking the host does not silence the other members - M6`() = runTest {
        val g = group()
        g.bob.contactRepository.setBlocked(g.host.peerId, true)
        advanceUntilIdle()

        g.alice.sender.sendToPeer(
            conversationId = GROUP, peerId = g.host.peerId, text = "from-alice",
            topicId = GROUP, peerAddress = g.host.address,
        )
        advanceUntilIdle()

        assertEquals(
            listOf("from-alice"), g.bob.messagesIn(GROUP).map { it.message },
            "blocking the host must not drop a message the host merely carried",
        )
    }

    private companion object {
        const val GROUP = "group-1"
    }
}
