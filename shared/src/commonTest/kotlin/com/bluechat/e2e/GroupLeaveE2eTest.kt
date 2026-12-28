package com.bluechat.e2e

import com.bluechat.data.ble.simulated.SimulatedAir
import com.bluechat.domain.group.GroupLeaving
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
 * Leaving a group, across three phones (M6).
 *
 * Three is the minimum that can show the point: a departure has to reach the member who was
 * *not* told directly, which only happens because the host passes it on. Two phones would pass
 * with the host doing nothing.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class GroupLeaveE2eTest {

    private val deviceScopes = mutableListOf<CoroutineScope>()

    @AfterTest
    fun tearDown() = deviceScopes.forEach { it.cancel() }

    private fun TestScope.deviceScope(): CoroutineScope =
        CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler)).also { deviceScopes += it }

    private class Group(
        val host: SimulatedDevice,
        val alice: SimulatedDevice,
        val bob: SimulatedDevice,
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
        return Group(host, alice, bob)
    }

    private suspend fun SimulatedDevice.membersOf(group: String) =
        conversationDirectory.find(group)?.members?.sorted()

    @Test
    fun `a member who leaves is dropped by the host and by the other member - M6`() = runTest {
        val g = group()

        val outcome = g.alice.leaving.leave(GROUP)
        advanceUntilIdle()

        assertEquals(GroupLeaving.Outcome.Left(told = true), outcome)
        assertEquals(
            listOf(g.bob.peerId).sorted(), g.host.membersOf(GROUP),
            "the host dropped Alice",
        )
        assertEquals(
            listOf(g.host.peerId).sorted(), g.bob.membersOf(GROUP),
            "Bob was told too, by the host -- he was never sent anything by Alice",
        )
    }

    @Test
    fun `leaving marks our own copy and keeps its history - M6`() = runTest {
        val g = group()
        g.host.sender.sendToGroup(GROUP, "before she left")
        advanceUntilIdle()

        g.alice.leaving.leave(GROUP)
        advanceUntilIdle()

        assertNotNull(g.alice.conversationDirectory.leftAt(GROUP), "Alice's copy says she left")
        assertEquals(
            listOf("before she left"), g.alice.messagesIn(GROUP).map { it.message },
            "what was said while she was in it is still there",
        )
    }

    @Test
    fun `a member who left is no longer sent the group's messages - M6`() = runTest {
        val g = group()
        g.alice.leaving.leave(GROUP)
        advanceUntilIdle()

        g.host.sender.sendToGroup(GROUP, "after she left")
        advanceUntilIdle()

        assertEquals(
            emptyList(), g.alice.messagesIn(GROUP).map { it.message },
            "the host no longer counts Alice in the audience",
        )
        assertEquals(listOf("after she left"), g.bob.messagesIn(GROUP).map { it.message })
    }

    @Test
    fun `a member who left is refused if they write anyway - M6`() = runTest {
        // Leaving is not only a local flag: the host has dropped her, so a message of hers is
        // now from somebody who is not a member and is refused on arrival.
        val g = group()
        g.alice.leaving.leave(GROUP)
        advanceUntilIdle()

        g.alice.sender.sendToPeer(
            conversationId = GROUP, peerId = g.host.peerId, text = "let me back in",
            topicId = GROUP, peerAddress = g.host.address,
        )
        advanceUntilIdle()

        assertEquals(emptyList(), g.host.messagesIn(GROUP).map { it.message })
        assertEquals(emptyList(), g.bob.messagesIn(GROUP).map { it.message })
    }

    @Test
    fun `a host cannot leave its own group - M6`() = runTest {
        val g = group()

        val outcome = g.host.leaving.leave(GROUP)
        advanceUntilIdle()

        assertEquals(GroupLeaving.Outcome.HostCannotLeave, outcome)
        assertNull(g.host.conversationDirectory.leftAt(GROUP), "nothing was marked")
        assertEquals(
            listOf(g.alice.peerId, g.bob.peerId).sorted(), g.host.membersOf(GROUP),
            "and nobody was removed",
        )
    }

    @Test
    fun `leaving twice is refused the second time - M6`() = runTest {
        val g = group()

        assertTrue(g.alice.leaving.leave(GROUP) is GroupLeaving.Outcome.Left)
        advanceUntilIdle()
        val again = g.alice.leaving.leave(GROUP)

        assertTrue(again is GroupLeaving.Outcome.NotPossible, "the second time, got $again")
    }

    @Test
    fun `one member cannot make another leave - M6`() = runTest {
        // Bob sends a departure naming Alice. The host is the only one who hears it, and refuses
        // it, so nobody's membership moves.
        val g = group()

        g.bob.client.sendGroupLeave(GROUP, g.alice.peerId)
        advanceUntilIdle()

        assertEquals(
            listOf(g.alice.peerId, g.bob.peerId).sorted(), g.host.membersOf(GROUP),
            "the host kept both of them",
        )
    }

    private companion object {
        const val GROUP = "group-leave-1"
    }
}
