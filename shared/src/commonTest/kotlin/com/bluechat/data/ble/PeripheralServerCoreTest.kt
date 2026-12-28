package com.bluechat.data.ble

import com.bluechat.data.identity.AuthorSignature
import com.bluechat.data.identity.KeyPairIdentity
import com.bluechat.data.identity.LinkGate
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
import kotlin.test.assertFalse
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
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

        /** How the client [id] opens a sealed envelope (F1); set by the test. */
        var open: (id: String, Envelope.Sealed) -> Envelope? = { _, sealed -> sealed }

        /** Everything [id] received, reassembled, decoded and opened as the client would. */
        fun decodedFor(id: String): List<Envelope> {
            val codec = ProtocolCodec(nextMessageId = { 0 })
            return sent.filter { it.first == id }
                .mapNotNull { codec.decode(id, it.second, 0L) }
                .mapNotNull { if (it is Envelope.Sealed) open(id, it) else it }
        }

        /** Only what went on the wire as it was, unopened. */
        fun rawFor(id: String): List<Envelope> {
            val codec = ProtocolCodec(nextMessageId = { 0 })
            return sent.filter { it.first == id }.mapNotNull { codec.decode(id, it.second, 0L) }
        }

        /** What [id] received after its handshake: messages, not Hello and profile. */
        fun messagesFor(id: String): List<Envelope> =
            decodedFor(id).filter { it !is Envelope.Hello && it !is Envelope.Profile }
    }

    private class Setup(
        val core: PeripheralServerCore<Handle>,
        val transport: RecordingTransport,
        val errors: MutableList<String>,
        val received: MutableList<PeerMessage>,
        /** What the core withdrew; with [errors], the message a platform server would show. */
        val retracted: MutableList<String> = mutableListOf(),
    ) {
        /** The platform's `lastError`, as `reportError` / `retractError` leave it. */
        var shown: String? = null
    }

    private class InMemoryLinkMemory : LinkMemory {
        val links = mutableMapOf<String, RememberedLink>()
        override fun remember(transportId: String, link: RememberedLink) { links[transportId] = link }
        override fun forget(transportId: String) { links.remove(transportId) }
        override fun forgetAll() = links.clear()
        override fun recall(): Map<String, RememberedLink> = links.toMap()
    }

    /** Clients a test makes for itself, so the transport can open what was sealed to them. */
    private val others = mutableListOf<TestClient>()

    /** A second address for an existing peer, as a rotation gives it. */
    private fun TestClient.movedTo(address: String) =
        TestClient(Handle(address), identity).also { others += it }

    /** A server process: a core of its own, over [memory] if it has one. */
    private fun TestScope.newCore(
        scope: CoroutineScope,
        memory: LinkMemory?,
        groupAudience: suspend (String, String) -> List<String> = { _, _ -> emptyList() },
        spoolGroupMessage: suspend (Envelope.Relayable) -> Unit = {},
        groupBacklog: suspend (String, String, Long) -> List<Envelope.Relayable> = { _, _, _ -> emptyList() },
    ): Setup {
        val transport = RecordingTransport().also { t ->
            t.open = { id, sealed -> (listOf(aliceApp, bobApp) + others).firstOrNull { it.id == id }?.open(sealed) }
        }
        val errors = mutableListOf<String>()
        var setup: Setup? = null
        val core = PeripheralServerCore(
            preferences = InMemoryAppPreferences(displayName = "Server"),
            identity = serverIdentity,
            transport = transport,
            confined = StandardTestDispatcher(testScheduler),
            scope = scope,
            reportError = { errors += it; setup?.shown = it },
            linkMemory = memory,
            retractError = { setup?.retracted?.add(it); if (setup?.shown == it) setup?.shown = null },
            groupAudience = groupAudience,
            spoolGroupMessage = spoolGroupMessage,
            groupBacklog = groupBacklog,
        )
        val received = mutableListOf<PeerMessage>()
        core.incomingMessages.onEach { received += it }.launchIn(scope)
        return Setup(core, transport, errors, received).also { setup = it }
    }

    /** Not `backgroundScope`, which `advanceUntilIdle()` does not drain. */
    private fun runCore(
        memory: LinkMemory? = null,
        groupAudience: suspend (String, String) -> List<String> = { _, _ -> emptyList() },
        spoolGroupMessage: suspend (Envelope.Relayable) -> Unit = {},
        groupBacklog: suspend (String, String, Long) -> List<Envelope.Relayable> = { _, _, _ -> emptyList() },
        block: suspend TestScope.(Setup) -> Unit,
    ) = runTest {
        val scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        try {
            val setup = newCore(scope, memory, groupAudience, spoolGroupMessage, groupBacklog)
            advanceUntilIdle()
            block(setup)
        } finally {
            scope.cancel()
        }
    }

    /** Like [runCore], plus a second process over the same memory, for a relaunch. */
    private fun runRelaunch(block: suspend TestScope.(InMemoryLinkMemory, relaunch: () -> Setup, Setup) -> Unit) {
        val memory = InMemoryLinkMemory()
        runTest {
            val scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
            try {
                val first = newCore(scope, memory)
                advanceUntilIdle()
                block(memory, { newCore(scope, memory) }, first)
            } finally {
                scope.cancel()
            }
        }
    }

    private val serverIdentity = KeyPairIdentity.generate()

    private var clientMessageIds = 0
    private val clientCodec = ProtocolCodec(nextMessageId = { clientMessageIds++ })

    /** A client app: its own key, and one gate per link, as `KableCentralController` has. */
    /** [identity] is a parameter so one peer can be given a second address, as rotation does. */
    private inner class TestClient(val handle: Handle, val identity: KeyPairIdentity = KeyPairIdentity.generate()) {
        var gate = LinkGate(identity)
        val id get() = handle.id

        /** Sealed on a sealed link (F1), as the real client's `writeEnvelope` does. */
        fun frames(envelope: Envelope) = clientCodec.encode(gate.seal(envelope), maxFrameSize = 20)

        /** Each box is opened once (the gate refuses a replay); tests read what arrived repeatedly. */
        private val opened = mutableMapOf<Pair<LinkGate, Long>, Envelope?>()

        fun open(sealed: Envelope.Sealed): Envelope? = opened.getOrPut(gate to sealed.seq) { gate.admit(sealed).deliver }

        fun textFrames(body: String) =
            frames(Envelope.Text(senderId = identity.peerId, messageId = "m-$body", sentAt = 0L, body = body))

        fun write(s: Setup, envelope: Envelope) = frames(envelope).forEach { s.core.frameReceived(id, handle, it) }

        /**
         * Connects, subscribes and completes the handshake as a client app would, then forgets
         * what the handshake sent, so tests see only their own traffic.
         */
        suspend fun TestScope.join(s: Setup, name: String = handle.id.replaceFirstChar(Char::uppercase)) {
            gate = LinkGate(identity)
            s.core.clientConnected(id, handle)
            write(s, gate.hello())
            s.core.clientSubscribed(id, handle)
            advanceUntilIdle()
            s.transport.decodedFor(id).forEach { gate.admit(it) }
            write(s, gate.profile(name))
            advanceUntilIdle()
            assertTrue(gate.verified, "the server's profile did not verify")
            s.transport.sent.removeAll { it.first == id }
        }
    }

    private val alice = Handle("alice")
    private val bob = Handle("bob")
    private val aliceApp = TestClient(alice)
    private val bobApp = TestClient(bob)

    // --- Client list ---------------------------------------------------------------------------

    @Test
    fun `no frame exceeds the attribute limit however large the transport says - defect 22`() = runCore { s ->
        // The Android server hands back `mtu - 3`, which is 514 at the 517 we negotiate. A
        // frame that big is rejected by the stack, so every message needing a second frame
        // was lost while the server reported it Sent.
        s.transport.frameSize = 514
        with(aliceApp) { join(s, "Alice") }
        s.transport.sent.removeAll { it.first == "alice" }

        s.core.sendTo(aliceApp.identity.peerId, messageId = "m1", body = "x".repeat(2_000))
        advanceUntilIdle()

        val frames = s.transport.sent.filter { it.first == "alice" }
        assertTrue(frames.isNotEmpty(), "the message was framed")
        assertTrue(
            frames.all { it.second.size <= MAX_ATT_VALUE_SIZE },
            "largest frame was ${frames.maxOf { it.second.size }}, over the $MAX_ATT_VALUE_SIZE limit",
        )
    }

    @Test
    fun `a client is listed under the name its profile announces - not the transport name`() = runCore { s ->
        s.core.clientConnected("alice", alice, name = "Pixel")
        s.core.frameReceived("bob", bob, bobApp.textFrames("hi").first())
        advanceUntilIdle()
        assertEquals(listOf("Pixel", null), s.core.connectedClients.value.map { it.name })

        with(aliceApp) { join(s, "Alice") }
        with(bobApp) { join(s, "Bob") }

        assertEquals(listOf("Alice", "Bob"), s.core.connectedClients.value.map { it.name })
        assertEquals(2, s.received.filterIsInstance<PeerMessage.Profile>().size, "profiles still reach the app")
    }

    @Test
    fun `clients appear once however they are first seen - and leave`() = runCore { s ->
        s.core.clientConnected("alice", alice, name = "Pixel")
        s.core.clientSubscribed("alice", alice)
        s.core.frameReceived("bob", bob, bobApp.textFrames("hi").first())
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

    // --- Handshake (M3) ------------------------------------------------------------------------

    @Test
    fun `subscribing sends our Hello to that client only`() = runCore { s ->
        s.core.clientConnected("bob", bob)
        s.core.clientSubscribed("alice", alice)
        advanceUntilIdle()

        val hello = assertIs<Envelope.Hello>(s.transport.decodedFor("alice").single())
        assertEquals(serverIdentity.peerId, hello.senderId)
        assertTrue(s.transport.decodedFor("bob").isEmpty())
    }

    @Test
    fun `a client that completes the handshake reaches the app under its key`() = runCore { s ->
        with(aliceApp) { join(s, "Alice") }

        val profile = assertIs<PeerMessage.Profile>(s.received.single())
        assertEquals(aliceApp.identity.peerId, profile.peerId)
        assertEquals("Alice", profile.displayName)
    }

    @Test
    fun `a client that asks before it subscribed gets our Hello first - then our profile`() = runCore { s ->
        s.core.clientConnected("alice", alice)
        aliceApp.write(s, aliceApp.gate.hello())
        advanceUntilIdle()
        assertTrue(s.transport.decodedFor("alice").isEmpty(), "nothing can reach a client before it subscribes")

        s.core.clientSubscribed("alice", alice)
        advanceUntilIdle()

        val sent = s.transport.decodedFor("alice")
        assertIs<Envelope.Hello>(sent[0])
        assertIs<Envelope.Profile>(sent[1])
        sent.forEach { aliceApp.gate.admit(it) }
        assertTrue(aliceApp.gate.verified)
    }

    @Test
    fun `a client that reconnects before we noticed it leave gets a fresh handshake`() = runCore { s ->
        with(aliceApp) { join(s) }
        s.received.clear()

        // No clientGone: the new link arrives under the same id while the old one is still listed.
        with(aliceApp) { join(s) }
        aliceApp.textFrames("on the new link").forEach { s.core.frameReceived("alice", alice, it) }
        advanceUntilIdle()

        assertEquals(listOf("on the new link"), s.received.filterIsInstance<PeerMessage.Text>().map { it.body })
        s.core.sendTo(aliceApp.identity.peerId, "m-1", "and back")
        assertEquals("and back", assertIs<Envelope.Text>(s.transport.messagesFor("alice").single()).body)
    }

    @Test
    fun `messages before the handshake are refused`() = runCore { s ->
        s.core.clientConnected("alice", alice)
        s.core.clientSubscribed("alice", alice)
        aliceApp.textFrames("too early").forEach { s.core.frameReceived("alice", alice, it) }
        advanceUntilIdle()

        assertTrue(s.received.isEmpty())
    }

    @Test
    fun `a message naming someone else than the link's peer is refused`() = runCore { s ->
        with(aliceApp) { join(s) }
        s.received.clear()

        aliceApp.write(s, Envelope.Text(senderId = bobApp.identity.peerId, messageId = "x", sentAt = 0L, body = "I am Bob"))
        aliceApp.write(s, Envelope.Text(senderId = aliceApp.identity.peerId, messageId = "y", sentAt = 0L, body = "I am Alice"))
        advanceUntilIdle()

        assertEquals(listOf("I am Alice"), s.received.filterIsInstance<PeerMessage.Text>().map { it.body })
    }

    @Test
    fun `after the handshake only sealed envelopes go to a client - and only sealed ones are heard`() = runCore { s ->
        with(aliceApp) { join(s) }
        s.received.clear()
        s.core.sendTo(aliceApp.identity.peerId, "r1", "a secret")
        s.core.sendReadReceipt(aliceApp.identity.peerId, "m-1")
        advanceUntilIdle()

        val wire = s.transport.rawFor("alice")
        assertEquals(2, wire.size)
        assertTrue(wire.all { it is Envelope.Sealed }, "plaintext on a sealed link: $wire")
        assertEquals(listOf("a secret"), s.transport.messagesFor("alice").filterIsInstance<Envelope.Text>().map { it.body })

        // Plaintext from the client now is someone injecting: refused, and the user is told.
        val plain = Envelope.Text(senderId = aliceApp.identity.peerId, messageId = "p", sentAt = 0L, body = "plain")
        clientCodec.encode(plain, maxFrameSize = 20).forEach { s.core.frameReceived("alice", alice, it) }
        advanceUntilIdle()
        assertTrue(s.received.isEmpty())
        assertEquals(PeripheralServerCore.IDENTITY_FAILED_MESSAGE, s.errors.lastOrNull())
    }

    @Test
    fun `an unsigned profile claiming a key is refused`() = runCore { s ->
        s.core.clientConnected("mallory", alice)
        s.core.clientSubscribed("mallory", alice)
        clientCodec.encode(Envelope.Profile(senderId = bobApp.identity.peerId, displayName = "Bob"), 20)
            .forEach { s.core.frameReceived("mallory", alice, it) }
        advanceUntilIdle()

        assertTrue(s.received.isEmpty())
        assertEquals(listOf(null), s.core.connectedClients.value.map { it.name })
    }

    @Test
    fun `a build before M3 is let in unverified - and gets our unsigned profile`() = runCore { s ->
        val oldId = "6f1c2d3e-0000-4000-8000-000000000001"
        val old = Handle("old")
        s.core.clientConnected("old", old)
        s.core.clientSubscribed("old", old)
        clientCodec.encode(Envelope.Profile(senderId = oldId, displayName = "Old phone"), 20)
            .forEach { s.core.frameReceived("old", old, it) }
        clientCodec.encode(Envelope.Text(senderId = oldId, messageId = "m", sentAt = 0L, body = "hi from 2026"), 20)
            .forEach { s.core.frameReceived("old", old, it) }
        advanceUntilIdle()

        assertEquals(oldId, assertIs<PeerMessage.Profile>(s.received[0]).peerId)
        assertEquals("hi from 2026", assertIs<PeerMessage.Text>(s.received[1]).body)
        val ours = s.transport.decodedFor("old").filterIsInstance<Envelope.Profile>().single()
        assertEquals(serverIdentity.peerId, ours.senderId)
        assertEquals(null, ours.signature, "an old build sent no nonce to sign")

        s.core.sendTo(oldId, "m-1", "it can still be answered")
        assertEquals("it can still be answered", assertIs<Envelope.Text>(s.transport.messagesFor("old").single()).body)
    }

    @Test
    fun `sending to a client that never finishes its handshake fails`() = runCore { s ->
        s.core.clientConnected("alice", alice)
        s.core.clientSubscribed("alice", alice)
        advanceUntilIdle()

        assertFailsWith<IllegalStateException> { s.core.sendTo(aliceApp.identity.peerId, "m-1", "hello?") }
        assertTrue(s.transport.messagesFor("alice").isEmpty())
    }

    // --- Receiving -----------------------------------------------------------------------------

    @Test
    fun `frames from a client are reassembled into one message`() = runCore { s ->
        with(aliceApp) { join(s) }
        val frames = aliceApp.textFrames("a message long enough for several frames")
        assertTrue(frames.size > 1)

        frames.forEach { s.core.frameReceived("alice", alice, it) }
        advanceUntilIdle()

        val text = assertIs<PeerMessage.Text>(s.received.filterIsInstance<PeerMessage.Text>().single())
        assertEquals("a message long enough for several frames", text.body)
        assertEquals("alice", text.transportId)
    }

    @Test
    fun `half a message from a client that left is dropped - not glued to its next one`() = runCore { s ->
        with(aliceApp) { join(s) }
        val first = aliceApp.textFrames("interrupted by leaving the room")
        s.core.frameReceived("alice", alice, first.first())
        s.core.clientGone("alice")
        advanceUntilIdle()

        with(aliceApp) { join(s) }
        aliceApp.textFrames("fresh start after coming back").forEach { s.core.frameReceived("alice", alice, it) }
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
        with(aliceApp) { join(s) }
        s.transport.frameSize = 23

        s.core.sendTo(aliceApp.identity.peerId, "m-1", "a body that needs more than one frame")

        assertTrue(s.transport.sent.size > 1)
        assertTrue(s.transport.sent.all { it.second.size <= 23 })
        val text = assertIs<Envelope.Text>(s.transport.messagesFor("alice").single())
        assertEquals("a body that needs more than one frame", text.body)
        assertEquals("m-1", text.messageId)
        assertEquals(serverIdentity.peerId, text.senderId)
    }

    @Test
    fun `a client is published with the identity its handshake proved`() = runCore { s ->
        with(aliceApp) { join(s, "Alice") }

        val client = s.core.connectedClients.value.single()
        assertEquals("alice", client.identifier)
        assertEquals(aliceApp.identity.peerId, client.peerId, "the link's identity reaches the app")
    }

    @Test
    fun `a client is published without an identity until its handshake proves one`() = runCore { s ->
        s.core.clientConnected("alice", alice)
        s.core.clientSubscribed("alice", alice)
        advanceUntilIdle()

        // A link to somebody we cannot name yet is a real state, not an error: it is what
        // every connection looks like for its first few hundred milliseconds.
        assertEquals(null, s.core.connectedClients.value.single().peerId)
    }

    @Test
    fun `a peer that comes back at a new address leaves no old link behind - defect 27`() = runCore { s ->
        with(aliceApp) { join(s, "Alice") }
        // The same person, a rotated address: a new entry, because the server knows nothing
        // of the old one until the platform reports it gone -- and on iOS that can take a while.
        val moved = aliceApp.movedTo("alice-rotated")
        with(moved) { join(s, "Alice") }

        val clients = s.core.connectedClients.value
        assertEquals(1, clients.size, "the peer is listed once, at the address it is reachable on")
        assertEquals("alice-rotated", clients.single().identifier)
        assertEquals(aliceApp.identity.peerId, clients.single().peerId)
    }

    @Test
    fun `sendTo follows a peer to its new address - defect 27`() = runCore { s ->
        with(aliceApp) { join(s, "Alice") }
        val moved = aliceApp.movedTo("alice-rotated")
        with(moved) { join(s, "Alice") }
        s.transport.sent.clear()

        s.core.sendTo(aliceApp.identity.peerId, "m-1", "over here")
        advanceUntilIdle()

        // Named by identity, so it goes where that peer is now. Addressed by the old link it
        // would have gone nowhere, which is what the orphaned server chat did (#27).
        assertTrue(s.transport.sent.none { it.first == "alice" }, "nothing went to the dead link")
        assertEquals("over here", assertIs<Envelope.Text>(s.transport.messagesFor("alice-rotated").single()).body)
    }

    @Test
    fun `sendTo an unknown client throws`() = runCore { s ->
        assertFailsWith<IllegalStateException> { s.core.sendTo("nobody-at-all", "m-1", "hello") }
    }

    @Test
    fun `sendTo throws when the client leaves part-way - and sends nothing more`() = runCore { s ->
        with(aliceApp) { join(s) }
        val gate = CompletableDeferred<Unit>()
        s.transport.gate = gate

        val sending = async { runCatching { s.core.sendTo(aliceApp.identity.peerId, "m-1", "a long message cut off half way") } }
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
        with(aliceApp) { join(s) }

        launch { s.core.sendTo(aliceApp.identity.peerId, "m-1", "first message, several frames long") }
        launch { s.core.sendTo(aliceApp.identity.peerId, "m-2", "second message, also several frames") }
        advanceUntilIdle()

        // Frames carry their message id at bytes 2..5; ids must come in two unbroken runs.
        val ids = s.transport.sent.map { (_, f) -> f.copyOfRange(2, 6).toList() }
        val runs = ids.zipWithNext().count { (a, b) -> a != b } + 1
        assertEquals(2, runs)
        assertEquals(
            listOf("first message, several frames long", "second message, also several frames"),
            s.transport.messagesFor("alice").filterIsInstance<Envelope.Text>().map { it.body },
        )
    }

    @Test
    fun `sendToAll reaches every client and skips none`() = runCore { s ->
        with(aliceApp) { join(s) }
        with(bobApp) { join(s) }

        assertEquals(2, s.core.sendToAll("m-1", "hello everyone"))

        assertEquals("hello everyone", assertIs<Envelope.Text>(s.transport.messagesFor("alice").single()).body)
        assertEquals("hello everyone", assertIs<Envelope.Text>(s.transport.messagesFor("bob").single()).body)
    }

    @Test
    fun `sendToAll with nobody connected reaches nobody`() = runCore { s ->
        assertEquals(0, s.core.sendToAll("m-1", "anyone?"))
        assertTrue(s.transport.sent.isEmpty())
    }

    @Test
    fun `one client failing does not stop the broadcast for the others - and is reported`() = runCore { s ->
        with(aliceApp) { join(s) }
        with(bobApp) { join(s) }
        s.transport.failFor = "alice"

        assertEquals(1, s.core.sendToAll("m-1", "hello"))

        assertEquals("hello", assertIs<Envelope.Text>(s.transport.messagesFor("bob").single()).body)
        assertTrue(s.errors.single().contains("alice"), "the failure was not reported: ${s.errors}")
    }

    @Test
    fun `a read receipt to an absent client is silently skipped`() = runCore { s ->
        s.core.sendReadReceipt("nobody-at-all", "m-1")
        assertTrue(s.transport.sent.isEmpty())
        assertTrue(s.errors.isEmpty())
    }

    @Test
    fun `a failing best-effort send is reported - not thrown`() = runCore { s ->
        with(aliceApp) { join(s) }
        s.transport.failWith = IllegalStateException("radio off")

        s.core.sendReadReceipt(aliceApp.identity.peerId, "m-1")
        s.core.clientSubscribed("bob", bob) // our Hello to it fails the same way
        advanceUntilIdle()

        assertEquals(2, s.errors.size)
        assertTrue(s.errors.all { "radio off" in it })
    }

    // --- State restoration (iOS relaunch) ------------------------------------------------------

    @Test
    fun `a finished handshake is remembered - and forgotten when the client goes`() = runRelaunch { memory, _, s ->
        aliceApp.run { join(s) }
        bobApp.run { join(s, name = "Bob") }
        val remembered = assertNotNull(memory.links["alice"])
        assertEquals(RememberedLink(aliceApp.identity.peerId, verified = true, name = "Alice"), remembered.copy(session = null))
        assertNotNull(remembered.session, "a sealed link's keys go with it (F1)")
        assertEquals(setOf("alice", "bob"), memory.links.keys)

        s.core.clientGone("alice")
        advanceUntilIdle()
        assertEquals(setOf("bob"), memory.links.keys)

        s.core.allClientsGone()
        advanceUntilIdle()
        assertTrue(memory.links.isEmpty())
    }

    @Test
    fun `after a relaunch - a carried-over client is heard without a new handshake`() = runRelaunch { _, relaunch, first ->
        aliceApp.run { join(first) }

        val s = relaunch()
        s.core.resumeClients(mapOf("alice" to alice))
        aliceApp.textFrames("woke you up").forEach { s.core.frameReceived("alice", alice, it) }
        advanceUntilIdle()

        val text = assertIs<PeerMessage.Text>(s.received.single())
        assertEquals("woke you up", text.body)
        assertEquals(listOf("Alice"), s.core.connectedClients.value.map { it.name })

        // And it can be answered at once: there is no handshake left to wait for.
        s.core.sendTo(aliceApp.identity.peerId, "r1", "back")
        assertEquals(listOf("back"), s.transport.messagesFor("alice").filterIsInstance<Envelope.Text>().map { it.body })
        assertTrue(s.transport.decodedFor("alice").none { it is Envelope.Hello || it is Envelope.Profile })
    }

    @Test
    fun `a carried-over client still cannot speak for anyone else`() = runRelaunch { _, relaunch, first ->
        aliceApp.run { join(first) }

        val s = relaunch()
        s.core.resumeClients(mapOf("alice" to alice))
        val mallory = KeyPairIdentity.generate().peerId
        aliceApp.frames(Envelope.Text(senderId = mallory, messageId = "x", sentAt = 0L, body = "forged"))
            .forEach { s.core.frameReceived("alice", alice, it) }
        advanceUntilIdle()

        assertTrue(s.received.isEmpty())
    }

    @Test
    fun `a remembered client the system did not carry over is forgotten - and must shake hands`() =
        runRelaunch { memory, relaunch, first ->
            aliceApp.run { join(first) }
            bobApp.run { join(first, name = "Bob") }

            val s = relaunch()
            s.core.resumeClients(mapOf("alice" to alice))
            bobApp.textFrames("still there?").forEach { s.core.frameReceived("bob", bob, it) }
            advanceUntilIdle()

            assertEquals(setOf("alice"), memory.links.keys)
            assertTrue(s.received.isEmpty(), "a text from a link nobody carried over got in")
        }

    @Test
    fun `a carried-over client that starts a new handshake gets one`() = runRelaunch { memory, relaunch, first ->
        aliceApp.run { join(first) }

        val s = relaunch()
        s.core.resumeClients(mapOf("alice" to alice))
        advanceUntilIdle()
        aliceApp.run { join(s, name = "Alice again") }

        assertEquals(listOf("Alice again"), s.core.connectedClients.value.map { it.name })
        assertEquals("Alice again", memory.links["alice"]?.name)
    }

    @Test
    fun `without a memory - resuming does nothing`() = runCore { s ->
        s.core.resumeClients(mapOf("alice" to alice))
        aliceApp.textFrames("hello?").forEach { s.core.frameReceived("alice", alice, it) }
        advanceUntilIdle()
        assertTrue(s.received.isEmpty())
    }

    // --- M3 errors on screen -------------------------------------------------------------------

    @Test
    fun `a client that names someone else is reported - until it leaves`() = runCore { s ->
        aliceApp.run { join(s) }
        bobApp.run { join(s, name = "Bob") }
        val forged = Envelope.Text(senderId = KeyPairIdentity.generate().peerId, messageId = "x", sentAt = 0L, body = "forged")
        aliceApp.write(s, forged)
        bobApp.write(s, forged.copy(messageId = "y"))
        advanceUntilIdle()
        assertEquals(PeripheralServerCore.IDENTITY_FAILED_MESSAGE, s.shown)

        // One of them leaving is not enough: the other is still here.
        s.core.clientGone("alice")
        advanceUntilIdle()
        assertEquals(PeripheralServerCore.IDENTITY_FAILED_MESSAGE, s.shown)

        s.core.clientGone("bob")
        advanceUntilIdle()
        assertNull(s.shown)
    }

    @Test
    fun `a message before the handshake is only logged`() = runCore { s ->
        s.core.clientConnected("alice", alice)
        aliceApp.textFrames("too early").forEach { s.core.frameReceived("alice", alice, it) }
        advanceUntilIdle()
        assertNull(s.shown)
    }

    @Test
    fun `a send to a client stuck in its handshake says why - until it completes`() = runCore { s ->
        s.core.clientConnected("alice", alice)
        s.core.clientSubscribed("alice", alice) // but it never sends its Hello
        advanceUntilIdle()

        val failure = async { runCatching { s.core.sendTo(aliceApp.identity.peerId, "m1", "hello?") } }
        advanceUntilIdle()
        assertEquals(PeripheralServerCore.HANDSHAKE_TIMEOUT_MESSAGE, failure.await().exceptionOrNull()?.message)
        assertEquals(PeripheralServerCore.HANDSHAKE_TIMEOUT_MESSAGE, s.shown)

        aliceApp.run { join(s) }
        assertNull(s.shown)
    }

    // ---- M4 §4.4: the host relays a group message to the other members (D10) ----

    /** A group message as a member's app builds it: signed, so the other members can check it. */
    private fun TestClient.groupText(body: String, group: String = GROUP) = AuthorSignature.sign(
        identity,
        Envelope.Text(
            senderId = identity.peerId, messageId = "m-$body", sentAt = 0L, body = body, conversationId = group,
        ),
    )

    @Test
    fun `a group message reaches the other members through the host - M4`() {
        // Clients cannot see each other, so this relay is the only way it travels. Bob opens it
        // with his own gate, which only works because the host re-sealed it for his link -- and
        // accepts Alice's senderId only because her signature came through unchanged.
        runCore(groupAudience = { _, author -> listOf(aliceApp, bobApp).map { it.identity.peerId } - author }) { s ->
            with(aliceApp) { join(s) }
            with(bobApp) { join(s) }
            s.transport.sent.clear()

            aliceApp.write(s, aliceApp.groupText("hello group"))
            advanceUntilIdle()

            val relayed = s.transport.messagesFor(bobApp.id).filterIsInstance<Envelope.Text>().single()
            assertEquals("hello group", relayed.body)
            assertEquals(aliceApp.identity.peerId, relayed.senderId, "it must still be Alice's")
            assertEquals(GROUP, relayed.conversationId)
            assertTrue(AuthorSignature.verifies(relayed), "the signature must survive the relay")
        }
    }

    @Test
    fun `a group message is not relayed back to its author`() {
        runCore(groupAudience = { _, author -> listOf(aliceApp, bobApp).map { it.identity.peerId } - author }) { s ->
            with(aliceApp) { join(s) }
            with(bobApp) { join(s) }
            s.transport.sent.clear()

            aliceApp.write(s, aliceApp.groupText("hello group"))
            advanceUntilIdle()

            assertTrue(s.transport.messagesFor(aliceApp.id).isEmpty(), "Alice wrote it")
        }
    }

    @Test
    fun `a direct message is never relayed`() {
        // The audience here would hand back Bob for anything; a direct message carries no
        // conversation, so the relay must not even ask.
        runCore(groupAudience = { _, _ -> listOf(bobApp.identity.peerId) }) { s ->
            with(aliceApp) { join(s) }
            with(bobApp) { join(s) }
            s.transport.sent.clear()

            aliceApp.write(s, Envelope.Text(aliceApp.identity.peerId, "m", 0L, "just to you"))
            advanceUntilIdle()

            assertTrue(s.transport.messagesFor(bobApp.id).isEmpty())
        }
    }

    @Test
    fun `a topic message is not relayed - only a group this phone hosts is`() {
        // What separates the two is the audience the app gives back, which is empty for a topic.
        runCore(groupAudience = { _, _ -> emptyList() }) { s ->
            with(aliceApp) { join(s) }
            with(bobApp) { join(s) }
            s.transport.sent.clear()

            aliceApp.write(s, aliceApp.groupText("in a topic", group = "topic-1"))
            advanceUntilIdle()

            assertTrue(s.transport.messagesFor(bobApp.id).isEmpty())
        }
    }

    @Test
    fun `a member who is away does not stop the others getting it`() {
        // Carol is in the group but not connected. Store-and-forward is D3 and separate; what
        // matters here is that she costs Bob nothing.
        val carol = KeyPairIdentity.generate()
        runCore(groupAudience = { _, author ->
            listOf(aliceApp.identity.peerId, bobApp.identity.peerId, carol.peerId) - author
        }) { s ->
            with(aliceApp) { join(s) }
            with(bobApp) { join(s) }
            s.transport.sent.clear()

            aliceApp.write(s, aliceApp.groupText("hello group"))
            advanceUntilIdle()

            assertEquals(1, s.transport.messagesFor(bobApp.id).filterIsInstance<Envelope.Text>().size)
        }
    }

    // ---- M4 §4.4 step 3: the host holds a group message for a member that was away (D3) ----

    @Test
    fun `a hosted group message is kept - so a member who was away can be given it - D3`() {
        val kept = mutableListOf<Envelope.Relayable>()
        runCore(
            groupAudience = { _, author -> listOf(aliceApp, bobApp).map { it.identity.peerId } - author },
            spoolGroupMessage = { kept += it },
        ) { s ->
            with(aliceApp) { join(s) }
            with(bobApp) { join(s) }

            aliceApp.write(s, aliceApp.groupText("hello group"))
            advanceUntilIdle()

            // The whole envelope, signature included: the author's clock is in the signature and
            // the app's own message table keeps the arrival time instead, so nothing could
            // rebuild this later.
            val held = kept.filterIsInstance<Envelope.Text>().single()
            assertEquals("hello group", held.body)
            assertTrue(AuthorSignature.verifies(held))
        }
    }

    @Test
    fun `nothing is kept for a conversation this phone does not host`() {
        val kept = mutableListOf<Envelope.Relayable>()
        runCore(groupAudience = { _, _ -> emptyList() }, spoolGroupMessage = { kept += it }) { s ->
            with(aliceApp) { join(s) }

            aliceApp.write(s, aliceApp.groupText("in someone else's group"))
            advanceUntilIdle()

            assertTrue(kept.isEmpty())
        }
    }

    @Test
    fun `a member asking to catch up is sent what it missed - oldest first`() {
        val missed = listOf("one", "two").map { bobApp.groupText(it) }
        runCore(groupBacklog = { conversation, requester, since ->
            assertEquals(GROUP, conversation)
            assertEquals(aliceApp.identity.peerId, requester, "the link's peer, not what the envelope claims")
            assertEquals(7L, since)
            missed
        }) { s ->
            with(aliceApp) { join(s) }
            s.transport.sent.clear()

            aliceApp.write(s, Envelope.Sync(aliceApp.identity.peerId, conversationId = GROUP, since = 7L))
            advanceUntilIdle()

            val sent = s.transport.messagesFor(aliceApp.id).filterIsInstance<Envelope.Text>()
            assertEquals(listOf("one", "two"), sent.map { it.body })
            assertTrue(sent.all { AuthorSignature.verifies(it) }, "the authors' signatures must survive")
            assertTrue(sent.all { it.senderId == bobApp.identity.peerId }, "Bob wrote them, not the host")
        }
    }

    @Test
    fun `a member that is up to date is told nothing`() {
        // The host answers with what the app hands back, and an up-to-date member is owed
        // nothing; this is only here to pin that an empty backlog sends no envelope at all.
        runCore(groupBacklog = { _, _, _ -> emptyList() }) { s ->
            with(aliceApp) { join(s) }
            s.transport.sent.clear()

            aliceApp.write(s, Envelope.Sync(aliceApp.identity.peerId, conversationId = GROUP, since = 7L))
            advanceUntilIdle()

            assertTrue(s.transport.messagesFor(aliceApp.id).isEmpty())
        }
    }

    @Test
    fun `a sync before the handshake is not answered`() {
        var asked = false
        runCore(groupBacklog = { _, _, _ -> asked = true; emptyList() }) { s ->
            // Connected and subscribed, but no profile: the gate has no peer for this link yet.
            s.core.clientConnected(aliceApp.id, aliceApp.handle)
            aliceApp.write(s, aliceApp.gate.hello())
            s.core.clientSubscribed(aliceApp.id, aliceApp.handle)
            advanceUntilIdle()
            aliceApp.write(s, Envelope.Sync(aliceApp.identity.peerId, conversationId = GROUP, since = 0L))
            advanceUntilIdle()

            assertFalse(asked, "a group's history is not handed out before we know who is asking")
        }
    }

    private companion object {
        const val GROUP = "group-1"
    }
}