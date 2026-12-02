package com.bluechat.data.ble

import com.bluechat.data.protocol.Envelope
import com.bluechat.data.protocol.ProtocolCodec
import com.bluechat.domain.model.PeerMessage
import com.bluechat.testing.InMemoryAppPreferences
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** The server logic shared by Android, iOS and the simulated server. */
@OptIn(ExperimentalCoroutinesApi::class)
class PeripheralServerCoreTest {

    /** A client handle as the platform would have one. */
    private data class Handle(val id: String)

    private class RecordingTransport : PeripheralServerCore.Transport<Handle> {
        val sent = mutableListOf<Pair<String, ByteArray>>()
        var frameSize = 20
        var failWith: Exception? = null

        /** Fails sends to this one client only. */
        var failFor: String? = null

        /** When set, the next send waits here: lets a test act in the middle of a message. */
        var gate: CompletableDeferred<Unit>? = null

        override fun maxFrameSize(client: Handle) = frameSize

        override suspend fun send(client: Handle, frame: ByteArray) {
            failWith?.let { throw it }
            if (client.id == failFor) throw IllegalStateException("link to ${client.id} broke")
            gate?.let { it.await(); gate = null }
            sent += client.id to frame
        }

        /** Everything [id] received, reassembled and decoded as the client would. */
        fun decodedFor(id: String): List<Envelope> {
            val codec = ProtocolCodec(nextMessageId = { 0 })
            return sent.filter { it.first == id }.mapNotNull { codec.decode(id, it.second, 0L) }
        }
    }

    private class Setup(
        val core: PeripheralServerCore<Handle>,
        val transport: RecordingTransport,
        val errors: MutableList<String>,
        val received: MutableList<PeerMessage>,
    )

    /** Not `backgroundScope`, which `advanceUntilIdle()` does not drain. */
    private fun runCore(block: suspend TestScope.(Setup) -> Unit) = runTest {
        val scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        try {
            val transport = RecordingTransport()
            val errors = mutableListOf<String>()
            val core = PeripheralServerCore(
                preferences = InMemoryAppPreferences(localPeerId = "peer-server", displayName = "Server"),
                transport = transport,
                confined = StandardTestDispatcher(testScheduler),
                scope = scope,
                reportError = { errors += it },
            )
            val received = mutableListOf<PeerMessage>()
            core.incomingMessages.onEach { received += it }.launchIn(scope)
            advanceUntilIdle()
            block(Setup(core, transport, errors, received))
        } finally {
            scope.cancel()
        }
    }

    private var clientMessageIds = 0
    private val clientCodec = ProtocolCodec(nextMessageId = { clientMessageIds++ })

    private fun clientFrames(body: String, senderId: String = "peer-alice") = clientCodec.encode(
        Envelope.Text(senderId = senderId, messageId = "m-$body", sentAt = 0L, body = body),
        maxFrameSize = 20,
    )

    private val alice = Handle("alice")
    private val bob = Handle("bob")

    // --- Client list ---------------------------------------------------------------------------

    @Test
    fun `a client is listed under the name its profile announces, not the transport name`() = runCore { s ->
        s.core.clientConnected("alice", alice, name = "Pixel")
        s.core.frameReceived("bob", bob, clientFrames("hi").first())
        advanceUntilIdle()
        assertEquals(listOf("Pixel", null), s.core.connectedClients.value.map { it.name })

        listOf("alice" to "Alice", "bob" to "Bob").forEach { (id, name) ->
            val profile = Envelope.Profile(senderId = "peer-$id", displayName = name)
            val handle = if (id == "alice") alice else bob
            clientCodec.encode(profile, maxFrameSize = 20).forEach { s.core.frameReceived(id, handle, it) }
        }
        advanceUntilIdle()

        assertEquals(listOf("Alice", "Bob"), s.core.connectedClients.value.map { it.name })
        assertEquals(2, s.received.filterIsInstance<PeerMessage.Profile>().size, "profiles still reach the app")
    }

    @Test
    fun `clients appear once however they are first seen, and leave`() = runCore { s ->
        s.core.clientConnected("alice", alice, name = "Pixel")
        s.core.clientSubscribed("alice", alice)
        s.core.frameReceived("bob", bob, clientFrames("hi").first())
        advanceUntilIdle()
        assertEquals(listOf("alice", "bob"), s.core.connectedClients.value.map { it.identifier })
        assertEquals("Pixel", s.core.connectedClients.value.first().name)

        s.core.clientGone("alice")
        advanceUntilIdle()
        assertEquals(listOf("bob"), s.core.connectedClients.value.map { it.identifier })

        s.core.allClientsGone()
        advanceUntilIdle()
        assertTrue(s.core.connectedClients.value.isEmpty())
    }

    @Test
    fun `subscribing announces our profile to that client only`() = runCore { s ->
        s.core.clientConnected("bob", bob)
        s.core.clientSubscribed("alice", alice)
        advanceUntilIdle()

        val profile = assertIs<Envelope.Profile>(s.transport.decodedFor("alice").single())
        assertEquals("peer-server", profile.senderId)
        assertEquals("Server", profile.displayName)
        assertTrue(s.transport.decodedFor("bob").isEmpty())
    }

    // --- Receiving -----------------------------------------------------------------------------

    @Test
    fun `frames from a client are reassembled into one message`() = runCore { s ->
        val frames = clientFrames("a message long enough for several frames")
        assertTrue(frames.size > 1)

        frames.forEach { s.core.frameReceived("alice", alice, it) }
        advanceUntilIdle()

        val text = assertIs<PeerMessage.Text>(s.received.single())
        assertEquals("a message long enough for several frames", text.body)
        assertEquals("alice", text.transportId)
    }

    @Test
    fun `half a message from a client that left is dropped, not glued to its next one`() = runCore { s ->
        val first = clientFrames("interrupted by leaving the room")
        s.core.frameReceived("alice", alice, first.first())
        s.core.clientGone("alice")
        advanceUntilIdle()

        clientFrames("fresh start after coming back").forEach { s.core.frameReceived("alice", alice, it) }
        // The rest of the interrupted message, arriving late, must not complete anything.
        first.drop(1).forEach { s.core.frameReceived("alice", alice, it) }
        advanceUntilIdle()

        assertEquals(
            listOf("fresh start after coming back"),
            s.received.filterIsInstance<PeerMessage.Text>().map { it.body },
        )
    }

    // --- Sending -------------------------------------------------------------------------------

    @Test
    fun `sendTo splits into frames that fit the client's size`() = runCore { s ->
        s.core.clientConnected("alice", alice)
        s.transport.frameSize = 23
        advanceUntilIdle()

        s.core.sendTo("alice", "m-1", "a body that needs more than one frame")

        assertTrue(s.transport.sent.size > 1)
        assertTrue(s.transport.sent.all { it.second.size <= 23 })
        val text = assertIs<Envelope.Text>(s.transport.decodedFor("alice").single())
        assertEquals("a body that needs more than one frame", text.body)
        assertEquals("m-1", text.messageId)
    }

    @Test
    fun `sendTo an unknown client throws`() = runCore { s ->
        assertFailsWith<IllegalStateException> { s.core.sendTo("nobody", "m-1", "hello") }
    }

    @Test
    fun `sendTo throws when the client leaves part-way, and sends nothing more`() = runCore { s ->
        s.core.clientConnected("alice", alice)
        advanceUntilIdle()
        val gate = CompletableDeferred<Unit>()
        s.transport.gate = gate

        val sending = async { runCatching { s.core.sendTo("alice", "m-1", "a long message cut off half way") } }
        advanceUntilIdle()
        s.core.clientGone("alice")
        advanceUntilIdle()
        gate.complete(Unit)
        advanceUntilIdle()

        assertIs<IllegalStateException>(sending.await().exceptionOrNull())
        assertEquals(1, s.transport.sent.size, "only the frame already in flight went out")
    }

    @Test
    fun `two messages sent at once do not interleave their frames`() = runCore { s ->
        s.core.clientConnected("alice", alice)
        advanceUntilIdle()

        launch { s.core.sendTo("alice", "m-1", "first message, several frames long") }
        launch { s.core.sendTo("alice", "m-2", "second message, also several frames") }
        advanceUntilIdle()

        // Frames carry their message id at bytes 2..5; ids must come in two unbroken runs.
        val ids = s.transport.sent.map { (_, f) -> f.copyOfRange(2, 6).toList() }
        val runs = ids.zipWithNext().count { (a, b) -> a != b } + 1
        assertEquals(2, runs)
        assertEquals(
            listOf("first message, several frames long", "second message, also several frames"),
            s.transport.decodedFor("alice").filterIsInstance<Envelope.Text>().map { it.body },
        )
    }

    @Test
    fun `sendToAll reaches every client and skips none`() = runCore { s ->
        s.core.clientConnected("alice", alice)
        s.core.clientConnected("bob", bob)
        advanceUntilIdle()

        assertEquals(2, s.core.sendToAll("m-1", "hello everyone"))

        assertEquals("hello everyone", assertIs<Envelope.Text>(s.transport.decodedFor("alice").single()).body)
        assertEquals("hello everyone", assertIs<Envelope.Text>(s.transport.decodedFor("bob").single()).body)
    }

    @Test
    fun `sendToAll with nobody connected reaches nobody`() = runCore { s ->
        assertEquals(0, s.core.sendToAll("m-1", "anyone?"))
        assertTrue(s.transport.sent.isEmpty())
    }

    @Test
    fun `one client failing does not stop the broadcast for the others, and is reported`() = runCore { s ->
        s.core.clientConnected("alice", alice)
        s.core.clientConnected("bob", bob)
        advanceUntilIdle()
        s.transport.failFor = "alice"

        assertEquals(1, s.core.sendToAll("m-1", "hello"))

        assertEquals("hello", assertIs<Envelope.Text>(s.transport.decodedFor("bob").single()).body)
        assertTrue(s.errors.single().contains("alice"), "the failure was not reported: ${s.errors}")
    }

    @Test
    fun `a read receipt to an absent client is silently skipped`() = runCore { s ->
        s.core.sendReadReceipt("nobody", "m-1")
        assertTrue(s.transport.sent.isEmpty())
        assertTrue(s.errors.isEmpty())
    }

    @Test
    fun `a failing best-effort send is reported, not thrown`() = runCore { s ->
        s.core.clientConnected("alice", alice)
        advanceUntilIdle()
        s.transport.failWith = IllegalStateException("radio off")

        s.core.sendReadReceipt("alice", "m-1")
        s.core.clientSubscribed("alice", alice) // the profile announcement fails the same way
        advanceUntilIdle()

        assertEquals(2, s.errors.size)
        assertTrue(s.errors.all { "radio off" in it })
    }
}
