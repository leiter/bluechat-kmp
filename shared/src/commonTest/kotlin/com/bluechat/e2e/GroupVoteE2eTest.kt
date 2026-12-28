package com.bluechat.e2e

import com.bluechat.data.ble.simulated.SimulatedAir
import com.bluechat.domain.interaction.Choice
import com.bluechat.domain.interaction.Votes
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
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * A vote in a hosted group, across three phones and the whole app stack (M6 step 1).
 *
 * Two phones cannot show this: the point is that a member's answer reaches the *other* member,
 * which only happens because the host relays it. This is also the test that would catch an
 * event leaving unsigned -- the unit tests build their events already signed, so they would
 * pass with nothing in the app signing at all, which is exactly what happened with messages
 * until `GroupRelayE2eTest` was written.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class GroupVoteE2eTest {

    private val deviceScopes = mutableListOf<CoroutineScope>()

    @AfterTest
    fun tearDown() = deviceScopes.forEach { it.cancel() }

    private fun TestScope.deviceScope(): CoroutineScope =
        CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler)).also { deviceScopes += it }

    private class Group(
        val host: SimulatedDevice,
        val alice: SimulatedDevice,
        val bob: SimulatedDevice,
        /** Kept, so a later phone can be put on the *same* air and actually reach the host. */
        val air: SimulatedAir,
    )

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
        return Group(host, alice, bob, air)
    }

    private suspend fun SimulatedDevice.voteIn(group: String) =
        Votes.allIn(interactions.eventsIn(group)).singleOrNull()

    @Test
    fun `a question a member asks reaches the host and the other member - M6`() = runTest {
        val g = group()

        val id = assertNotNull(g.alice.votes.startVote(GROUP, "Pizza tonight?"))
        advanceUntilIdle()

        for (phone in listOf(g.host, g.alice, g.bob)) {
            val vote = assertNotNull(phone.voteIn(GROUP), "no vote on ${phone.name}")
            assertEquals("Pizza tonight?", vote.question)
            assertEquals(id, vote.interactionId)
            assertEquals(g.alice.peerId, vote.startedBy, "asked by Alice, not by the host that relayed it")
        }
    }

    @Test
    fun `an answer from one member is counted on the other - M6`() = runTest {
        // The whole reason a vote belongs in a group: everybody sees the same tally, and the
        // only path between the two members is through the host.
        val g = group()
        val id = assertNotNull(g.alice.votes.startVote(GROUP, "Pizza tonight?"))
        advanceUntilIdle()

        g.bob.votes.answer(GROUP, id, Choice.Yes)
        advanceUntilIdle()

        assertEquals(1, assertNotNull(g.alice.voteIn(GROUP)).yes, "Bob's answer reached Alice")
        assertEquals(1, assertNotNull(g.host.voteIn(GROUP)).yes)
        assertEquals(Choice.Yes, assertNotNull(g.bob.voteIn(GROUP)).choiceOf(g.bob.peerId))
    }

    @Test
    fun `everybody reaches the same tally - M6`() = runTest {
        val g = group()
        val id = assertNotNull(g.host.votes.startVote(GROUP, "Pizza tonight?"))
        advanceUntilIdle()

        g.alice.votes.answer(GROUP, id, Choice.Yes)
        g.bob.votes.answer(GROUP, id, Choice.No)
        g.host.votes.answer(GROUP, id, Choice.Yes)
        advanceUntilIdle()

        for (phone in listOf(g.host, g.alice, g.bob)) {
            val vote = assertNotNull(phone.voteIn(GROUP), phone.name)
            assertEquals(2, vote.yes, "yes on ${phone.name}")
            assertEquals(1, vote.no, "no on ${phone.name}")
            assertEquals(3, vote.voted, "voters on ${phone.name}")
        }
    }

    @Test
    fun `changing your mind replaces your answer everywhere - M6`() = runTest {
        val g = group()
        val id = assertNotNull(g.host.votes.startVote(GROUP, "Pizza tonight?"))
        advanceUntilIdle()

        g.alice.votes.answer(GROUP, id, Choice.Yes)
        advanceUntilIdle()
        g.alice.votes.answer(GROUP, id, Choice.No)
        advanceUntilIdle()

        for (phone in listOf(g.host, g.alice, g.bob)) {
            val vote = assertNotNull(phone.voteIn(GROUP), phone.name)
            assertEquals(0, vote.yes, "yes on ${phone.name}")
            assertEquals(1, vote.no, "no on ${phone.name}")
            assertEquals(1, vote.voted, "one voter, not two answers, on ${phone.name}")
        }
    }

    @Test
    fun `a member that was away is given the vote when it comes back - M6`() = runTest {
        // An event is spooled by the host exactly as a message is, so catching up carries the
        // question and the answers alike.
        val g = group()
        g.bob.client.disconnect()
        advanceUntilIdle()

        val id = assertNotNull(g.alice.votes.startVote(GROUP, "Pizza tonight?"))
        advanceUntilIdle()
        g.alice.votes.answer(GROUP, id, Choice.Yes)
        advanceUntilIdle()
        assertEquals(null, g.bob.voteIn(GROUP), "nothing while away")

        g.bob.client.connect(g.host.address)
        advanceUntilIdle()

        val vote = assertNotNull(g.bob.voteIn(GROUP))
        assertEquals("Pizza tonight?", vote.question)
        assertEquals(1, vote.yes)
    }

    @Test
    fun `the starter can close it and everybody sees that - M6`() = runTest {
        val g = group()
        val id = assertNotNull(g.alice.votes.startVote(GROUP, "Pizza tonight?"))
        advanceUntilIdle()

        g.alice.votes.close(GROUP, id)
        advanceUntilIdle()

        for (phone in listOf(g.host, g.alice, g.bob)) {
            assertTrue(assertNotNull(phone.voteIn(GROUP), phone.name).isClosed, "closed on ${phone.name}")
        }
    }

    @Test
    fun `somebody else closing it changes nothing - M6`() = runTest {
        // Enforced on every device by the rules, not by whoever receives it first: Bob's close
        // does travel, and every phone ignores it.
        val g = group()
        val id = assertNotNull(g.alice.votes.startVote(GROUP, "Pizza tonight?"))
        advanceUntilIdle()

        g.bob.votes.close(GROUP, id)
        advanceUntilIdle()

        for (phone in listOf(g.host, g.alice, g.bob)) {
            assertFalse(assertNotNull(phone.voteIn(GROUP), phone.name).isClosed, "open on ${phone.name}")
        }
    }

    @Test
    fun `an event from somebody not in the group is not filed - M6`() = runTest {
        // The door, not the rules: a stranger's event never reaches the fold at all.
        val g = group()
        // On the group's own air: a stranger on an air of its own cannot reach the host at all,
        // so the test would pass without the rule it is meant to be about.
        val stranger = SimulatedDevice(g.air, "Stranger", deviceScope())
        stranger.conversationDirectory.seedGroup(GROUP, g.host.peerId, listOf(g.host.peerId))
        stranger.client.connect(g.host.address)
        advanceUntilIdle()

        stranger.votes.startVote(GROUP, "Let me in?")
        advanceUntilIdle()

        assertEquals(null, g.host.voteIn(GROUP), "the host filed nothing from a non-member")
    }

    private companion object {
        const val GROUP = "group-vote-1"
    }
}
