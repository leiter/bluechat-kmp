package com.bluechat.data.ble

import com.bluechat.domain.model.RadioState
import com.bluechat.data.identity.KeyPairIdentity
import com.bluechat.data.identity.LinkGate
import com.bluechat.data.protocol.Envelope
import com.bluechat.data.protocol.ProtocolCodec
import com.bluechat.domain.model.ConnectionState
import com.bluechat.domain.model.PeerMessage
import com.bluechat.testing.InMemoryAppPreferences
import com.juul.kable.Characteristic
import com.juul.kable.Descriptor
import com.juul.kable.DiscoveredCharacteristic
import com.juul.kable.DiscoveredService
import com.juul.kable.ExperimentalApi
import com.juul.kable.Identifier
import com.juul.kable.Peripheral
import com.juul.kable.State
import com.juul.kable.WriteType
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.onSubscription
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.uuid.Uuid
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The client's connection lifecycle (defect #16), against fake kable peripherals.
 *
 * What a fake cannot show is how a real stack behaves; these pin down what this class does
 * with the peripherals it is given. Whether the zombie link is gone needs two phones.
 */
@OptIn(ExperimentalCoroutinesApi::class, ExperimentalApi::class)
class KableCentralControllerTest {

    /**
     * Records what the controller did to it, in order, into [events]. It also plays the server
     * app's side of the handshake (M3), as [serverIdentity]: its Hello when notifications are
     * enabled, its signed profile once the controller's Hello arrives.
     */
    @OptIn(ExperimentalApi::class)
    private class FakePeripheral(
        val name0: String,
        private val events: MutableList<String>,
        serverIdentity: KeyPairIdentity,
    ) : Peripheral {
        override val scope: CoroutineScope = CoroutineScope(Job())
        private val _state = MutableStateFlow<State>(State.Disconnected())
        override val state: StateFlow<State> = _state
        override val identifier: Identifier get() = error("not used")
        override val name: String? = name0
        /** What the peer offers. A test takes our service away to stand in for a stopped server. */
        val discovered = MutableStateFlow<List<DiscoveredService>?>(null)
        override val services: StateFlow<List<DiscoveredService>?> = discovered

        /** When set, [disconnect] waits here, as kable waits for the stack. */
        var disconnectGate: CompletableDeferred<Unit>? = null

        /** When true, writes are never acknowledged. */
        var hangWrites = false

        /** A server that never sends its Hello: the handshake cannot finish. */
        var silent = false

        var closed = false
        val written = mutableListOf<ByteArray>()
        val inbound = MutableSharedFlow<ByteArray>(extraBufferCapacity = 64)

        val gate = LinkGate(serverIdentity)

        // Counting ids: the client's reassembler drops a message id it has just completed.
        private var nextId = 0
        private val codec = ProtocolCodec(nextMessageId = { nextId++ })

        /** Sealed on a sealed link (F1), as `PeripheralServerCore.send` does. */
        fun frames(envelope: Envelope) = codec.encode(gate.seal(envelope), maxFrameSize = 100)

        /** What the client's writes amounted to, through this server's gate (opened if sealed). */
        val admitted = mutableListOf<Envelope>()

        /** The raw envelopes, unopened: what a listener on the radio would see. */
        val onTheWire = mutableListOf<Envelope>()

        override suspend fun connect(): CoroutineScope {
            events += "$name0 connect"
            _state.value = State.Connected(scope)
            return scope
        }

        override suspend fun disconnect() {
            events += "$name0 disconnect"
            disconnectGate?.await()
            _state.value = State.Disconnected()
        }

        /** The peer or the stack ends the link. */
        fun drop() {
            _state.value = State.Disconnected(State.Disconnected.Status.PeripheralDisconnected)
        }

        override fun close() {
            events += "$name0 close"
            closed = true
        }

        override suspend fun maximumWriteValueLengthForType(writeType: WriteType) = 100
        override suspend fun rssi() = -50

        override suspend fun write(characteristic: Characteristic, data: ByteArray, writeType: WriteType) {
            if (hangWrites) awaitCancellation()
            written += data
            val envelope = codec.decode("client", data, 0L) ?: return
            onTheWire += envelope
            val admission = gate.admit(envelope)
            admission.deliver?.let { admitted += it }
            if (admission.answerWithProfile) {
                // As PeripheralServerCore: a client that asks before it subscribed is answered
                // on subscribing. The controller writes its Hello before it subscribes.
                if (subscribed) frames(gate.profile("Server")).forEach { inbound.tryEmit(it) } else owesProfile = true
            }
        }

        private var subscribed = false
        private var owesProfile = false

        override fun observe(characteristic: Characteristic, onSubscription: suspend () -> Unit): Flow<ByteArray> =
            inbound.onSubscription {
                // The CCCD write: a real server answers it with its Hello.
                subscribed = true
                if (silent) return@onSubscription onSubscription()
                frames(gate.hello()).forEach { emit(it) }
                if (owesProfile) {
                    owesProfile = false
                    frames(gate.profile("Server")).forEach { emit(it) }
                }
                onSubscription()
            }

        override suspend fun read(characteristic: Characteristic): ByteArray = error("not used")
        override suspend fun read(descriptor: Descriptor): ByteArray = error("not used")
        override suspend fun write(descriptor: Descriptor, data: ByteArray) = error("not used")
    }

    private class Setup(
        val controller: KableCentralController,
        /** The peripherals handed out, oldest first. */
        val peripherals: List<FakePeripheral>,
        val events: MutableList<String>,
        val received: List<PeerMessage>,
    ) {
        val latest get() = peripherals.last()

        /** What [peripheral] received as text, decoded and opened as the server would. */
        fun textsOn(peripheral: FakePeripheral): List<String> =
            peripheral.admitted.filterIsInstance<Envelope.Text>().map { it.body }
    }

    /** Not `backgroundScope`, which `advanceUntilIdle()` does not drain. */
    private fun runController(
        radio: FixedBluetoothRadio = FixedBluetoothRadio(),
        silentServer: Boolean = false,
        block: suspend TestScope.(Setup) -> Unit,
    ) = runTest {
        val scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        try {
            val events = mutableListOf<String>()
            val peripherals = mutableListOf<FakePeripheral>()
            val controller = KableCentralController(
                appPreferences = InMemoryAppPreferences(displayName = "Me"),
                identity = clientIdentity,
                scope = scope,
                peripheralFor = { _ ->
                    FakePeripheral("p${peripherals.size + 1}", events, serverIdentity)
                        .also { it.silent = silentServer }
                        .also { peripherals += it }
                },
                rssiPollIntervalMillis = 0,
                radio = radio,
            )
            val received = mutableListOf<PeerMessage>()
            controller.incomingMessages.onEach { received += it }.launchIn(scope)
            block(Setup(controller, peripherals, events, received))
        } finally {
            scope.cancel()
        }
    }

    /** The least a [DiscoveredService] can be: this test only ever looks at its uuid. */
    private class FakeService(override val serviceUuid: Uuid) : DiscoveredService {
        override val characteristics: List<DiscoveredCharacteristic> = emptyList()
    }

    private val server = "AA:BB:CC:DD:EE:01"
    private val serverIdentity = KeyPairIdentity.generate()
    private val clientIdentity = KeyPairIdentity.generate()

    /** Ids well clear of the fake's handshake frames, which count from 0. */
    /** A text from the server on [peripheral]'s link, sealed as the server would send it (F1). */
    private fun serverFrames(peripheral: FakePeripheral, body: String, senderId: String = serverIdentity.peerId) =
        peripheral.frames(Envelope.Text(senderId = senderId, messageId = "m-$body", sentAt = 0L, body = body))

    /**
     * Defect #21: a scan that died because Bluetooth or Location was off left its message on
     * screen for good. Nothing watches those switches, so only retrying notices the cause is
     * fixed.
     */
    @Test
    fun `a failed scan retries and clears its error once scanning works again`() = runTest {
        val scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        try {
            var locationOn = false
            val controller = KableCentralController(
                appPreferences = InMemoryAppPreferences(displayName = "Me"),
                identity = clientIdentity,
                scope = scope,
                peripheralFor = { null },
                rssiPollIntervalMillis = 0,
                scanDispatcher = StandardTestDispatcher(testScheduler),
                advertisements = {
                    flow {
                        if (!locationOn) {
                            // kable's UnmetRequirementException has an internal constructor,
                            // so this stands in for it; the mapping of its reasons to messages
                            // is covered by describeScanFailure's own test.
                            throw IllegalStateException("Location services are disabled")
                        }
                        awaitCancellation()
                    }
                },
            )

            controller.startScan()
            advanceTimeBy(100)
            runCurrent()
            assertEquals("Scan failed: Location services are disabled", controller.lastError.value)

            // Still off: the retry must not blink the banner off and on again.
            advanceTimeBy(11_000)
            runCurrent()
            assertNotNull(controller.lastError.value)

            // The user turns Location on. The next retry gets a scan that keeps running.
            locationOn = true
            advanceTimeBy(12_000)
            runCurrent()
            assertNull(controller.lastError.value)
        } finally {
            scope.cancel()
        }
    }

    /**
     * Device session 2026-12-26: the 7a held a working link, its picker still offered the
     * Pixel 2's *previous* random address, and pressing Connect tore the live link down to
     * chase that dead address -- three attempts, 30 s each, reaching nobody. Resolving the
     * target and building the peripheral now happen before anything is detached, so an address
     * that leads nowhere costs nothing.
     */
    @Test
    fun `a connect to an unreachable address leaves a working link alone - device session 2026-12-26`() = runTest {
        val scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        try {
            val events = mutableListOf<String>()
            val dead = "DE:AD:DE:AD:DE:AD"
            val controller = KableCentralController(
                appPreferences = InMemoryAppPreferences(displayName = "Me"),
                identity = clientIdentity,
                scope = scope,
                peripheralFor = { id ->
                    if (id == dead) null else FakePeripheral("p1", events, serverIdentity)
                },
                rssiPollIntervalMillis = 0,
                radio = FixedBluetoothRadio(),
            )

            controller.connect(server)
            advanceUntilIdle()
            assertEquals(ConnectionState.Connected, controller.connectionState.value)

            controller.connect(dead)
            advanceUntilIdle()

            assertEquals(
                ConnectionState.Connected,
                controller.connectionState.value,
                "the working link survived a connect to an address that cannot be reached",
            )
            assertEquals(server, controller.connectedDeviceId.value, "still connected to the same peer")
            assertTrue(
                events.none { "disconnect" in it || "close" in it },
                "nothing was torn down: $events",
            )
        } finally {
            scope.cancel()
        }
    }

    /**
     * Defect #23: a server that stops closes its GATT server, but the *central* owns the ACL
     * link, so the connection stays up and the client went on reporting "Connected" for
     * minutes -- finding out only when a send failed with "Service not found". The stack does
     * say the services changed; acting on that makes it an ordinary drop.
     */
    @Test
    fun `a peer that takes our service away is treated as disconnected - defect 23`() = runController { s ->
        s.controller.connect(server)
        advanceUntilIdle()
        val peripheral = s.peripherals.single()
        assertEquals(ConnectionState.Connected, s.controller.connectionState.value)

        // Discovery completing changes nothing while our service is there.
        peripheral.discovered.value = listOf(FakeService(BleGattProfile.SERVICE_UUID))
        advanceUntilIdle()
        assertEquals(ConnectionState.Connected, s.controller.connectionState.value)

        // The server stops: the link survives, the service does not.
        peripheral.discovered.value = listOf(FakeService(Uuid.parse("0000180a-0000-1000-8000-00805f9b34fb")))
        advanceUntilIdle()

        assertTrue(
            s.events.any { "disconnect" in it },
            "the link was dropped rather than left looking healthy: ${s.events}",
        )
        assertTrue(
            s.peripherals.size > 1,
            "and handed to the auto-reconnect, which tried a fresh peripheral: ${s.events}",
        )
    }

    @Test
    fun `reconnecting while the previous disconnect is still running keeps the new link`() = runController { s ->
        s.controller.connect(server)
        advanceUntilIdle()
        val first = s.latest
        // The stack takes its time to confirm the disconnect.
        first.disconnectGate = CompletableDeferred()

        val leaving = launch { s.controller.disconnect() }
        runCurrent()
        s.controller.connect(server)
        advanceUntilIdle()
        val second = s.latest

        // Now the old disconnect finishes. Before the fix, this wiped the new connection.
        first.disconnectGate!!.complete(Unit)
        advanceUntilIdle()
        leaving.join()

        assertEquals(ConnectionState.Connected, s.controller.connectionState.value)
        assertEquals(server, s.controller.connectedDeviceId.value)

        s.controller.send("m1", "still here")
        assertEquals(listOf("still here"), s.textsOn(second))

        serverFrames(second, "hello back").forEach { second.inbound.emit(it) }
        advanceUntilIdle()
        assertEquals(listOf("hello back"), s.received.filterIsInstance<PeerMessage.Text>().map { it.body })
    }

    @Test
    fun `connecting again without disconnecting closes the previous link first`() = runController { s ->
        s.controller.connect(server)
        advanceUntilIdle()

        // E.g. the chat was left with the system back gesture, which does not disconnect.
        s.controller.connect(server)
        advanceUntilIdle()

        val (first, second) = s.peripherals
        assertTrue(first.closed, "the previous link was not released")
        assertTrue(
            s.events.indexOf("p1 disconnect") < s.events.indexOf("p2 connect"),
            "the old link must be gone before the new one connects: ${s.events}",
        )
        assertEquals(ConnectionState.Connected, s.controller.connectionState.value)
        assertTrue(!second.closed)
    }

    @Test
    fun `a disconnect whose caller is cancelled still completes`() = runController { s ->
        s.controller.connect(server)
        advanceUntilIdle()
        s.latest.disconnectGate = CompletableDeferred()

        // As when leaving the chat cleared the screen's scope mid-disconnect.
        val screen = launch { s.controller.disconnect() }
        runCurrent()
        screen.cancel()
        advanceUntilIdle()

        assertEquals(ConnectionState.Disconnected, s.controller.connectionState.value)
        assertNull(s.controller.connectedDeviceId.value)

        s.latest.disconnectGate!!.complete(Unit)
        advanceUntilIdle()
        assertTrue(s.latest.closed, "the link was never released")
    }

    @Test
    fun `an unacknowledged write fails the message and the link is replaced`() = runController { s ->
        s.controller.connect(server)
        advanceUntilIdle()
        val dead = s.latest
        dead.hangWrites = true
        // Every value, not only the last: the fake reconnects at once and clears it again.
        val errors = mutableListOf<String?>()
        backgroundScope.launch { s.controller.lastError.collect { errors += it } }

        val sending = async { runCatching { s.controller.send("m1", "into the void") } }
        advanceTimeBy(KableCentralController.WRITE_TIMEOUT_MILLIS + 1)
        runCurrent()
        assertTrue(sending.await().isFailure, "a write nobody acknowledged must fail, not hang")
        assertTrue(errors.any { it?.contains("stopped responding") == true }, "no error was shown: $errors")

        advanceUntilIdle()
        assertTrue(dead.closed, "the unresponsive link was not released")
        val fresh = s.latest
        assertTrue(fresh !== dead, "no new link was made")
        assertEquals(ConnectionState.Connected, s.controller.connectionState.value)
        assertNull(s.controller.lastError.value, "the error outlived the reconnect that resolved it")

        s.controller.send("m2", "second try")
        assertEquals(listOf("second try"), s.textsOn(fresh))
    }

    @Test
    fun `a link the peer drops is reconnected on a fresh peripheral`() = runController { s ->
        s.controller.connect(server)
        advanceUntilIdle()
        val lost = s.latest

        lost.drop()
        advanceUntilIdle()

        assertTrue(lost.closed)
        assertEquals(2, s.peripherals.size)
        assertEquals(ConnectionState.Connected, s.controller.connectionState.value)
        assertEquals(0, s.controller.reconnectAttempt.value)
    }

    @Test
    fun `after the user disconnects - the old link's late events change nothing`() = runController { s ->
        s.controller.connect(server)
        advanceUntilIdle()
        val old = s.latest

        s.controller.disconnect()
        advanceUntilIdle()
        // A stale "dropped" from the old peripheral must not start a reconnect.
        old.drop()
        advanceUntilIdle()

        assertEquals(1, s.peripherals.size, "a reconnect was started behind the user's back")
        assertEquals(ConnectionState.Disconnected, s.controller.connectionState.value)
        assertFailsWith<IllegalStateException> { s.controller.send("m1", "nobody there") }
    }

    @Test
    fun `a connection completes the handshake both ways before anything is sent`() = runController { s ->
        s.controller.connect(server)
        advanceUntilIdle()

        assertTrue(s.latest.gate.verified, "the server could not verify us")
        val profile = s.received.filterIsInstance<PeerMessage.Profile>().single()
        assertEquals(serverIdentity.peerId, profile.peerId)

        s.controller.send("m1", "after the handshake")
        assertEquals(listOf("after the handshake"), s.textsOn(s.latest))

        // F1: past the handshake, nothing readable goes on the air.
        val afterHandshake = s.latest.onTheWire.filterNot { it is Envelope.Hello || it is Envelope.Profile }
        assertTrue(afterHandshake.isNotEmpty() && afterHandshake.all { it is Envelope.Sealed }, "$afterHandshake")
    }

    @Test
    fun `a message from the server naming someone else is refused`() = runController { s ->
        s.controller.connect(server)
        advanceUntilIdle()

        serverFrames(s.latest, "I am someone else", senderId = KeyPairIdentity.generate().peerId).forEach { s.latest.inbound.emit(it) }
        serverFrames(s.latest, "I am the server").forEach { s.latest.inbound.emit(it) }
        advanceUntilIdle()

        assertEquals(listOf("I am the server"), s.received.filterIsInstance<PeerMessage.Text>().map { it.body })
    }

    @Test
    fun `scan failures are explained in words the user can act on`() = runController { s ->
        // kable's own messages on iOS, which carry no type to match on.
        val unauthorized = IllegalStateException("Application isn't authorized to use the Bluetooth low energy role")
        val unsupported = IllegalStateException("This device doesn't support the Bluetooth low energy central or client role")
        val other = RuntimeException("Scanning too frequently")

        assertTrue("not allowed" in s.controller.describeScanFailure(unauthorized))
        assertTrue("does not support" in s.controller.describeScanFailure(unsupported))
        assertEquals("Scan failed: Scanning too frequently", s.controller.describeScanFailure(other))
    }

    // --- The Bluetooth error pass -------------------------------------------------------------

    @Test
    fun `while Bluetooth is off a dropped link waits for it - without using up its attempts`() {
        val radio = FixedBluetoothRadio()
        runController(radio) { s ->
            s.controller.connect(server)
            advanceUntilIdle()

            radio.state.value = RadioState.Off
            s.latest.drop()
            // Far longer than the five attempts' backoff: before, the link was abandoned here.
            advanceTimeBy(30 * 60_000L)
            runCurrent()
            assertEquals(1, s.peripherals.size, "it tried to reconnect with Bluetooth off")
            assertEquals(ConnectionState.Reconnecting, s.controller.connectionState.value)
            assertNull(s.controller.lastError.value)

            radio.state.value = RadioState.On
            advanceUntilIdle()
            assertEquals(2, s.peripherals.size)
            assertEquals(ConnectionState.Connected, s.controller.connectionState.value)
        }
    }

    @Test
    fun `a send that times out in the handshake says why - until the handshake completes`() =
        runController(silentServer = true) { s ->
            s.controller.connect(server)
            advanceUntilIdle()

            assertFailsWith<IllegalStateException> { s.controller.send("m1", "too early") }
            assertEquals(KableCentralController.HANDSHAKE_TIMEOUT_MESSAGE, s.controller.lastError.value)

            // The server finally says hello; our profile goes out, and the message retires.
            s.latest.frames(s.latest.gate.hello()).forEach { s.latest.inbound.emit(it) }
            advanceUntilIdle()
            assertNull(s.controller.lastError.value)
        }

    @Test
    fun `a server that names someone else is reported - not only logged`() = runController { s ->
        s.controller.connect(server)
        advanceUntilIdle()

        serverFrames(s.latest, "forged", senderId = KeyPairIdentity.generate().peerId).forEach { s.latest.inbound.emit(it) }
        advanceUntilIdle()

        assertEquals(KableCentralController.IDENTITY_FAILED_MESSAGE, s.controller.lastError.value)
        assertTrue(s.received.none { it is PeerMessage.Text })
    }
}
