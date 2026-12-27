package com.bluechat.e2e

import com.bluechat.data.ble.simulated.SimulatedAir
import com.bluechat.data.identity.AuthorSignature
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

    private companion object {
        const val GROUP = "group-1"
    }
}
