package com.bluechat.presentation.chat

import com.bluechat.domain.identity.LocalIdentity
import com.bluechat.domain.group.GroupLeaving
import com.bluechat.domain.interaction.InteractionDraft
import com.bluechat.testing.InMemoryConversationDirectory
import com.bluechat.domain.messaging.MessageSender
import com.bluechat.presentation.conversations.FakeConversationRepository
import com.bluechat.presentation.conversations.FakePeripheralServer

import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import com.bluechat.domain.model.Contact
import com.bluechat.domain.model.PendingMessage
import com.bluechat.domain.notification.ConversationVisibility
import com.bluechat.domain.repository.MessageQueueRepository
import com.bluechat.domain.repository.PeerDirectory
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.advanceUntilIdle
import app.cash.turbine.test
import com.bluechat.domain.model.BleDevice
import com.bluechat.domain.model.ChatMessage
import com.bluechat.domain.model.Conversation
import com.bluechat.domain.model.ConnectionState
import com.bluechat.domain.model.PeerMessage
import com.bluechat.domain.model.PeerProtocol
import com.bluechat.domain.model.DeliveryStatus
import com.bluechat.domain.repository.BleController
import com.bluechat.domain.repository.ChatRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.time.Clock
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class ChatViewModelTest {

    private val testDispatcher = StandardTestDispatcher()
    private lateinit var fakeBleController: FakeBleController
    private lateinit var fakeChatRepository: FakeChatRepository

    private val testDeviceId = "test-device-123"
    private val GROUP_ID = "group-1"

    @BeforeTest
    fun setup() {
        Dispatchers.setMain(testDispatcher)
        fakeBleController = FakeBleController()
        fakeChatRepository = FakeChatRepository()
    }

    @AfterTest
    fun tearDown() {
        Dispatchers.resetMain()
    }

    /** Shared by the ViewModel and its sender, so a client of ours is the same client to both. */
    private val fakeServer = FakePeripheralServer()

    @Test
    fun `a read receipt in a group names the group - M4 step 4`() = runTest {
        // It goes to the host, which counts; a receipt without the group would be taken for a
        // direct-chat one and mark the host's own message Read instead.
        fakeChatRepository.setUnread(GROUP_ID, "uuid-1")
        val viewModel = createViewModel(contact = peerSupporting(), topicId = GROUP_ID, group = true)

        viewModel.onVisibilityChanged(true)
        advanceUntilIdle()

        assertEquals(GROUP_ID, fakeBleController.receiptGroups["uuid-1"])
    }

    @Test
    fun `a read receipt in a direct chat names no conversation`() = runTest {
        // Every build before M4 sends it this way, and a topic still does: the author is the
        // peer on the other end of the link.
        fakeChatRepository.setUnread(testDeviceId, "uuid-2")
        val viewModel = createViewModel(contact = peerSupporting())

        viewModel.onVisibilityChanged(true)
        advanceUntilIdle()

        assertNull(fakeBleController.receiptGroups["uuid-2"])
    }

    @Test
    fun `a group that was never named is still called something`() = runTest {
        // The name is optional when making one, and the chat list already calls an unnamed
        // group "Group Chat". The screen said "Chat", which is what a nameless *peer* is
        // called (seen on a device).
        val viewModel = createViewModel(contact = peerSupporting(), topicId = GROUP_ID, group = true)

        viewModel.state.test {
            advanceUntilIdle()
            assertEquals(Conversation.BROADCAST_TITLE, expectMostRecentItem().deviceName)
            cancelAndIgnoreRemainingEvents()
        }
    }

    private fun createViewModel(
        contact: Contact? = null,
        key: String = testDeviceId,
        topicId: String? = null,
        keys: Flow<String>? = null,
        /** M4: seed [topicId] as a group rather than a topic. */
        group: Boolean = false,
        /**
         * M4 §4.3: a group this phone **hosts**, keyed on the group itself -- which is how a
         * host's screen is reached, a member's being keyed on the host as its person.
         */
        hostsGroup: Boolean = false,
    ): ChatViewModel {
        // One directory for the ViewModel and the sender: a topic send checks the same contact
        // the top bar reads (D9).
        val peers = FakePeerDirectory(key, contact, keys)
        // The topic's member is the peer: that is whose build the sender checks (D9).
        val directory = InMemoryConversationDirectory(peers).apply {
            topicId?.let { if (group) seedGroup(it, hostId = key, members = listOf(key), title = null) else seedTopic(it, key) }
            // "local" is the in-memory directory's own id: a group of ours, not the peer's.
            if (hostsGroup) seedGroup(GROUP_ID, hostId = "local", members = listOf(key), title = null)
        }
        return ChatViewModel(
            transportId = if (hostsGroup) GROUP_ID else testDeviceId,
            bleController = fakeBleController,
            chatRepository = fakeChatRepository,
            peerDirectory = peers,
            server = fakeServer,
            messageQueueRepository = queue,
            conversationVisibility = ConversationVisibility(),
            topicId = topicId,
            conversationDirectory = directory,
            sender = MessageSender(fakeChatRepository, queue, fakeBleController, fakeServer, FakeConversationRepository(), directory, peers),
            identity = NamedIdentity("local"),
            groupLeaving = GroupLeaving(directory, peers, fakeBleController, NamedIdentity("local")),
        )
    }

    @Test
    fun `the host of a group is offered adding people to it - M4`() = runTest {
        val viewModel = createViewModel(contact = peerSupporting(), hostsGroup = true)

        viewModel.state.test {
            advanceUntilIdle()
            assertEquals(GROUP_ID, expectMostRecentItem().hostedGroupId)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `a member of a group is not offered adding people to it - M4`() = runTest {
        // Only the owner changes a conversation. A member's screen is keyed on the host, and
        // the group it carries belongs to that host, so there is nothing here to offer.
        val viewModel = createViewModel(contact = peerSupporting(), topicId = GROUP_ID, group = true)

        viewModel.state.test {
            advanceUntilIdle()
            assertNull(expectMostRecentItem().hostedGroupId)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `a direct chat is not offered adding people to it - M4`() = runTest {
        val viewModel = createViewModel(contact = peerSupporting())

        viewModel.state.test {
            advanceUntilIdle()
            assertNull(expectMostRecentItem().hostedGroupId)
            cancelAndIgnoreRemainingEvents()
        }
    }


    @Test
    fun `a group we are a member of offers leaving - M6`() = runTest {
        val viewModel = createViewModel(contact = peerSupporting(), topicId = GROUP_ID, group = true)

        viewModel.state.test {
            advanceUntilIdle()
            val state = expectMostRecentItem()
            assertEquals(GROUP_ID, state.leavableGroupId)
            assertFalse(state.hasLeft)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `a group we host does not offer leaving - M6`() = runTest {
        // The rule that needed deciding: a host may not leave, because it is the relay, the
        // spool and the tally -- and on a member's copy the host is in `members`, so announcing
        // its departure would make everyone drop the peer the group is reached through.
        val viewModel = createViewModel(contact = peerSupporting(), hostsGroup = true)

        viewModel.state.test {
            advanceUntilIdle()
            val state = expectMostRecentItem()
            assertNull(state.leavableGroupId, "a host is not offered the action")
            assertEquals(GROUP_ID, state.hostedGroupId, "it is still our group to add people to")
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `a topic does not offer leaving - M6`() = runTest {
        // A topic has two people in it: leaving one is deleting it, which is another action.
        val viewModel = createViewModel(contact = peerSupporting(), topicId = "topic-1")

        viewModel.state.test {
            advanceUntilIdle()
            assertNull(expectMostRecentItem().leavableGroupId)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `leaving takes the composer away and keeps the screen - M6`() = runTest {
        val viewModel = createViewModel(contact = peerSupporting(), topicId = GROUP_ID, group = true)

        viewModel.state.test {
            advanceUntilIdle()
            viewModel.leaveGroup()
            advanceUntilIdle()
            val state = expectMostRecentItem()
            assertTrue(state.hasLeft, "the composer is replaced")
            assertNull(state.leavableGroupId, "and it cannot be left twice")
            cancelAndIgnoreRemainingEvents()
        }
    }
    @Test
    fun `one screen reaches a peer through whichever role its contact records - M4`() = runTest {
        // A peer that dialled us: there is no link of ours to it, and the reply has to go out
        // through the peripheral role. Before M4 this needed a second screen, and choosing the
        // wrong one of the two is what defects #19, #26 and #27 all were.
        fakeServer.setClients(testDeviceId)
        val theirs = peerSupporting().copy(reachedAsServer = true)
        val viewModel = createViewModel(contact = theirs, key = testDeviceId)

        viewModel.sendMessage("over the peripheral role")
        advanceUntilIdle()

        assertEquals(
            listOf(Triple(testDeviceId, "over the peripheral role", null as String?)),
            fakeServer.sentTo.toList(),
        )
        assertTrue(fakeBleController.sentMessages.isEmpty(), "and not over the central role")
    }

    @Test
    fun `a peer that dialled us is away when the server is not listing it - not when our own link drops`() = runTest {
        // The central link belongs to somebody else's conversation entirely; reading it here
        // said "Connected" about a client that had walked away.
        fakeBleController.setConnectionState(ConnectionState.Connected)
        val theirs = peerSupporting().copy(reachedAsServer = true)
        val viewModel = createViewModel(contact = theirs, key = testDeviceId)

        viewModel.state.test {
            advanceUntilIdle()
            // Not awaitItem: ChatUiState's own default is Connected, which is the seed.
            assertEquals(ConnectionState.Disconnected, expectMostRecentItem().connectionState)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `a chat with a peer that dialled us offers no Disconnect - M4`() = runTest {
        // There is no link of ours to drop. Offering it would drop whatever the central
        // happened to be connected to, which is somebody else's conversation (found on a
        // device the day the two chat screens merged).
        fakeServer.setClients(testDeviceId)
        val theirs = peerSupporting().copy(reachedAsServer = true)
        val viewModel = createViewModel(contact = theirs, key = testDeviceId)

        viewModel.state.test {
            advanceUntilIdle()
            val state = expectMostRecentItem()
            assertEquals(ConnectionState.Connected, state.connectionState, "it is connected")
            assertFalse(state.canDisconnect, "but not by us")
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `a chat over our own link does offer Disconnect`() = runTest {
        fakeBleController.setConnectionState(ConnectionState.Connected)
        val viewModel = createViewModel(contact = peerSupporting(), key = testDeviceId)

        viewModel.state.test {
            advanceUntilIdle()
            assertTrue(expectMostRecentItem().canDisconnect)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `a message is not sent over somebody else's link - device session 2026-12-27`() = runTest {
        // Open Alice's chat while the one link we have is to Bob. Nothing in the chat screen
        // used to say which peer it was for, and `send` takes no peer -- it writes to whatever
        // link is up -- so the message went to Bob and was filed under Alice, shown as Sent.
        // Under F1 it is sealed to Bob's key, so Bob can read it.
        fakeBleController.setConnectionState(ConnectionState.Connected)
        fakeBleController.setConnectedTo("somebody-else")
        val viewModel = createViewModel()

        viewModel.sendMessage("meant for Alice")
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(emptyList(), fakeBleController.sentMessages)
        // Not sent is not the same as lost: it belongs in Alice's outbox.
        assertEquals(1, queue.pending.size)
    }

    @Test
    fun `a chat connected to somebody else does not call itself connected - device session 2026-12-27`() = runTest {
        fakeBleController.setConnectionState(ConnectionState.Connected)
        fakeBleController.setConnectedTo("somebody-else")
        val viewModel = createViewModel()

        val seen = mutableListOf<ConnectionState>()
        val job = launch { viewModel.state.collect { seen += it.connectionState } }
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(ConnectionState.Disconnected, seen.last())
        job.cancel()
    }

    @Test
    fun `the chat follows its peer to a rotated address - device session 2026-12-27`() = runTest {
        // The peer-scoping fix compares the live link against the contact's address. That
        // address is rewritten when the controller follows a rotation (E2), so reading it once
        // would leave this screen calling its own peer's link somebody else's -- Disconnected,
        // with everything queueing, while the link is right there.
        val peers = FakePeerDirectory(testDeviceId, peerSupporting())
        val viewModel = ChatViewModel(
            transportId = testDeviceId,
            bleController = fakeBleController,
            chatRepository = fakeChatRepository,
            peerDirectory = peers,
            server = fakeServer,
            messageQueueRepository = queue,
            conversationVisibility = ConversationVisibility(),
            topicId = null,
            sender = MessageSender(
                fakeChatRepository, queue, fakeBleController, FakePeripheralServer(),
                FakeConversationRepository(), InMemoryConversationDirectory(peers), peers,
            ),
        )
        val seen = mutableListOf<ConnectionState>()
        val job = launch { viewModel.state.collect { seen += it.connectionState } }

        // The peer turns up at a new address, as it does after a rotation.
        fakeBleController.setConnectionState(ConnectionState.Connected)
        fakeBleController.setConnectedTo("rotated-address")
        testDispatcher.scheduler.advanceUntilIdle()
        assertEquals(ConnectionState.Disconnected, seen.last(), "an unknown address is not ours yet")

        // The handshake names it, so the contact is rewritten; the chat must follow.
        peers.contacts.value = peerSupporting().copy(lastTransportId = "rotated-address")
        testDispatcher.scheduler.advanceUntilIdle()
        assertEquals(ConnectionState.Connected, seen.last(), "the chat should follow its peer")

        viewModel.sendMessage("after the rotation")
        testDispatcher.scheduler.advanceUntilIdle()
        assertEquals(listOf("after the rotation"), fakeBleController.sentMessages)
        job.cancel()
    }

    private val queue = FakeMessageQueue()

    /** A peer whose build announces [capabilities]; M2's `conversations` by default. */
    private fun peerSupporting(capabilities: Set<String> = setOf(PeerProtocol.CONVERSATIONS)) = Contact(
        contactId = testDeviceId,
        announcedName = null,
        nickname = null,
        lastTransportId = testDeviceId,
        firstSeenAt = 0L,
        lastSeenAt = 0L,
        protocol = PeerProtocol(PeerProtocol.VERSION, capabilities),
    )

    @Test
    fun `a connect that throws is reported rather than fatal - device session 2026-12-26`() = runTest {
        // kable throws from its own handler, in this coroutine's context. With only a `finally`
        // the exception left `viewModelScope.launch` and killed the process on the phone.
        fakeBleController.connectFailure = IllegalStateException("Disconnect detected")
        val viewModel = createViewModel()
        val shown = mutableListOf<String?>()
        val job = launch { viewModel.state.collect { shown += it.errorMessage } }
        testDispatcher.scheduler.advanceUntilIdle()

        viewModel.connect()
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(listOf(testDeviceId), fakeBleController.connectCalls)
        assertTrue(
            "Disconnect detected" in shown,
            "the failure should reach the screen, was $shown",
        )
        assertEquals(false, viewModel.state.value.isConnecting, "it should stop connecting")
        job.cancel()
    }

    @Test
    fun `a queued reply drains once the peer id is known - device session 2026-12-26`() = runTest {
        // A reply typed into a notification is filed under the peer id. A chat opened from the
        // picker starts keyed on the transport address, so draining on the connection alone
        // looked for the address, found nothing, and -- one `distinctUntilChanged` later -- never
        // tried again: the reply stayed Queued over a healthy link.
        val peerId = "PU0ffeIURhNqg83PBRCkJosZgZVRALF6askdWy3Nj7U"
        val keys = MutableStateFlow(testDeviceId)
        queue.enqueue(peerId, "7:uuid-7:queued from the notification")
        fakeBleController.setConnectionState(ConnectionState.Connected)

        createViewModel(keys = keys)
        testDispatcher.scheduler.advanceUntilIdle()
        assertTrue(
            fakeBleController.sentMessages.isEmpty(),
            "nothing is keyed on the address, so nothing should have gone out yet",
        )

        keys.value = peerId // the peer announces itself
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(listOf("queued from the notification"), fakeBleController.sentMessages)
        assertTrue(peerId in queue.drainedFor, "the outbox was drained for the peer id")
    }

    @Test
    fun `in a topic - a message is stored there and sent with the topic's id - M2`() = runTest {
        fakeBleController.setConnectionState(ConnectionState.Connected)
        // Connected *to this peer*: a link with no address is a state the radio never reports,
        // and since the peer-scoping fix the chat rightly refuses to send over a link it
        // cannot attribute to its own peer.
        fakeBleController.setConnectedTo(testDeviceId)
        val viewModel = createViewModel(contact = peerSupporting(), topicId = "topic-1")
        testDispatcher.scheduler.advanceUntilIdle()

        viewModel.sendMessage("about the trip")
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals("topic-1", fakeChatRepository.insertedMessages.single().conversationId)
        assertEquals(listOf<String?>("topic-1"), fakeBleController.sentConversationIds)
    }

    @Test
    fun `in a topic - a peer that went back to a pre-M2 build gets nothing - D9`() = runTest {
        fakeBleController.setConnectionState(ConnectionState.Connected)
        // Announces `sealed` but not `conversations`: an M3 build, or one that downgraded.
        val viewModel = createViewModel(contact = peerSupporting(setOf(PeerProtocol.SEALED)), topicId = "topic-1")
        testDispatcher.scheduler.advanceUntilIdle()

        viewModel.sendMessage("about the trip")
        testDispatcher.scheduler.advanceUntilIdle()

        // Nothing on the wire, and nothing stored: it would have landed in their direct chat.
        assertEquals(emptyList(), fakeBleController.sentConversationIds)
        assertEquals(emptyList(), fakeChatRepository.insertedMessages)
    }

    @Test
    fun `the direct chat sends no conversation id - as every build expects - M2`() = runTest {
        fakeBleController.setConnectionState(ConnectionState.Connected)
        fakeBleController.setConnectedTo(testDeviceId)
        val viewModel = createViewModel()
        testDispatcher.scheduler.advanceUntilIdle()

        viewModel.sendMessage("hi")
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(testDeviceId, fakeChatRepository.insertedMessages.single().conversationId)
        assertEquals(listOf<String?>(null), fakeBleController.sentConversationIds)
    }

    @Test
    fun `state updates when connection state changes`() = runTest {
        fakeBleController.setConnectionState(ConnectionState.Connected)
        testDispatcher.scheduler.advanceUntilIdle()

        val initialState = fakeBleController.connectionState.value
        assertEquals(ConnectionState.Connected, initialState)

        fakeBleController.setConnectionState(ConnectionState.Disconnected)
        testDispatcher.scheduler.advanceUntilIdle()

        val updatedState = fakeBleController.connectionState.value
        assertEquals(ConnectionState.Disconnected, updatedState)
    }

    @Test
    fun `repository stores and retrieves messages correctly`() = runTest {
        val testMessage = ChatMessage(
            id = 0,
            conversationId = testDeviceId,
            message = "Hello",
            isFromLocalUser = true,
            timestamp = 1000L,
            deliveryStatus = DeliveryStatus.Sent,
        )

        val insertedId = fakeChatRepository.insertMessage(testMessage)
        assertEquals(1L, insertedId)

        fakeChatRepository.getMessagesForConversation(testDeviceId).test {
            val messages = awaitItem()
            assertEquals(1, messages.size)
            assertEquals("Hello", messages.first().message)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `repository updates message status correctly`() = runTest {
        val testMessage = ChatMessage(
            id = 0,
            conversationId = testDeviceId,
            message = "Test",
            isFromLocalUser = true,
            timestamp = 1000L,
            deliveryStatus = DeliveryStatus.Sending,
        )

        val id = fakeChatRepository.insertMessage(testMessage)
        fakeChatRepository.updateMessageStatus(id, DeliveryStatus.Sent)

        assertEquals(1, fakeChatRepository.statusUpdates.size)
        assertEquals(id to DeliveryStatus.Sent, fakeChatRepository.statusUpdates.first())
    }

    @Test
    fun `bleController send succeeds and fails as expected`() = runTest {
        // Test success
        fakeBleController.send("msg-1", "Test message")
        assertEquals(1, fakeBleController.sentMessages.size)
        assertEquals("Test message", fakeBleController.sentMessages.first())

        // Test failure
        fakeBleController.shouldFailSend = true
        var caughtException = false
        try {
            fakeBleController.send("msg-2", "Should fail")
        } catch (e: Exception) {
            caughtException = true
        }
        assertTrue(caughtException)
    }

    @Test
    fun `disconnect sets flag correctly`() = runTest {
        assertFalse(fakeBleController.disconnectCalled)
        fakeBleController.disconnect()
        assertTrue(fakeBleController.disconnectCalled)
    }

    @Test
    fun `incoming messages are emitted correctly`() = runTest {
        val incomingFlow = fakeBleController.incomingMessages

        incomingFlow.test {
            fakeBleController.emitIncomingMessage(
                PeerMessage.Text(
                    transportId = testDeviceId,
                    peerId = "peer-1",
                    messageId = "msg-1",
                    sentAt = 0L,
                    body = "Hello from remote",
                )
            )
            val received = awaitItem()
            assertIs<PeerMessage.Text>(received)
            assertEquals("Hello from remote", received.body)
            cancelAndIgnoreRemainingEvents()
        }
    }

    /**
     * The Connect button on a disconnected client chat. Before it, the only control there was
     * "Disconnect" on an already dropped link, and anything typed sat in the outbox until the
     * user reconnected from another screen.
     */
    @Test
    fun `connect re-arms the auto-reconnect and refreshes the advertisement first`() = runTest {
        val viewModel = createViewModel()
        fakeBleController.setConnectionState(ConnectionState.Disconnected)

        viewModel.connect()
        fakeBleController.advertise(testDeviceId)
        advanceUntilIdle()

        assertEquals(listOf(testDeviceId), fakeBleController.connectCalls)
        // The auto-reconnect gives up after five attempts and stays given up (#17).
        assertEquals(listOf(true), fakeBleController.autoReconnectCalls)
        // Connecting from a stale cache fails with "no longer in range" after exactly the
        // long outage this button is for, so the scan is held while connecting...
        assertEquals(
            listOf(setOf("chat-connect")),
            fakeBleController.scanHoldsWhenConnecting,
        )
        // ...and released afterwards: the controller is a singleton others scan through.
        assertTrue(fakeBleController.scanHolds.isEmpty(), "the scan hold must be released")
    }

    @Test
    fun `connect waits for the peer to advertise before connecting`() = runTest {
        // A fixed sleep was a coin toss: the advertisement cache is in memory, so it is empty
        // after every app start, and connect() fails outright without an advertisement.
        val viewModel = createViewModel()
        fakeBleController.setConnectionState(ConnectionState.Disconnected)

        viewModel.connect()
        advanceTimeBy(5_000)
        runCurrent()
        assertTrue(fakeBleController.connectCalls.isEmpty(), "must not connect before the peer shows up")

        fakeBleController.advertise(testDeviceId)
        advanceUntilIdle()
        assertEquals(listOf(testDeviceId), fakeBleController.connectCalls)
    }

    @Test
    fun `connect gives up waiting and tries anyway`() = runTest {
        // The controller has the last word on whether it can reach the address, and says so
        // in its own words; waiting for ever would just look stuck.
        val viewModel = createViewModel()
        fakeBleController.setConnectionState(ConnectionState.Disconnected)

        viewModel.connect()
        advanceUntilIdle()

        assertEquals(listOf(testDeviceId), fakeBleController.connectCalls)
        assertTrue(fakeBleController.scanHolds.isEmpty(), "the scan hold must be released")
    }

    @Test
    fun `connect dials the contact's address - not the conversation id`() = runTest {
        // The chat list opens this screen with the *peer id*; only the picker passes an
        // address. Handing a peer id to the controller matches no advertisement that will
        // ever arrive, and every Connect failed with "Device is no longer in range".
        val peerId = "peer-aaaa-bbbb"
        val address = "AA:BB:CC:DD:EE:01"
        val viewModel = createViewModel(
            key = peerId,
            contact = Contact(
                contactId = peerId,
                announcedName = null,
                nickname = null,
                lastTransportId = address,
                firstSeenAt = 0L,
                lastSeenAt = 0L,
                isFavourite = false,
                isBlocked = false,
            ),
        )
        fakeBleController.setConnectionState(ConnectionState.Disconnected)

        viewModel.connect()
        fakeBleController.advertise(address)
        advanceUntilIdle()

        assertEquals(listOf(address), fakeBleController.connectCalls)
    }

    /**
     * Device session 2026-12-26: after a restart the stored address belonged to nobody -- the
     * peer's random address had rotated -- and with only an address to go on there was no way
     * to find it again. The name goes with the request so the controller can follow it.
     */
    @Test
    fun `connect asks for the peer by name as well as by address - device session 2026-12-26`() = runTest {
        val peerId = "peer-aaaa-bbbb"
        val address = "AA:BB:CC:DD:EE:01"
        val viewModel = createViewModel(
            key = peerId,
            contact = Contact(
                contactId = peerId,
                announcedName = "Pixel2",
                nickname = null,
                lastTransportId = address,
                firstSeenAt = 0L,
                lastSeenAt = 0L,
            ),
        )
        fakeBleController.setConnectionState(ConnectionState.Disconnected)

        viewModel.connect()
        fakeBleController.advertise(address)
        advanceUntilIdle()

        assertEquals(listOf(address), fakeBleController.connectCalls)
        assertEquals(listOf<String?>("Pixel2"), fakeBleController.connectNames, "the peer's name went with it")
    }

    /** A contact nobody has named has no advertised name to offer, only a truncated id. */
    @Test
    fun `an unnamed contact contributes no name to hunt by`() = runTest {
        val peerId = "peer-aaaa-bbbb"
        val address = "AA:BB:CC:DD:EE:01"
        val viewModel = createViewModel(
            key = peerId,
            contact = Contact(
                contactId = peerId,
                announcedName = null,
                nickname = null,
                lastTransportId = address,
                firstSeenAt = 0L,
                lastSeenAt = 0L,
            ),
        )
        fakeBleController.setConnectionState(ConnectionState.Disconnected)

        viewModel.connect()
        fakeBleController.advertise(address)
        advanceUntilIdle()

        assertEquals(listOf<String?>(null), fakeBleController.connectNames)
    }

    @Test
    fun `connect does not start a second attempt while one is running`() = runTest {
        val viewModel = createViewModel()
        fakeBleController.setConnectionState(ConnectionState.Disconnected)

        viewModel.connect()
        viewModel.connect()
        advanceUntilIdle()

        assertEquals(listOf(testDeviceId), fakeBleController.connectCalls)
    }

    @Test
    fun `repository deletes messages for device`() = runTest {
        val testMessage = ChatMessage(
            id = 0,
            conversationId = testDeviceId,
            message = "To be deleted",
            isFromLocalUser = true,
            timestamp = 1000L,
            deliveryStatus = DeliveryStatus.Sent,
        )

        fakeChatRepository.insertMessage(testMessage)
        fakeChatRepository.deleteMessagesForConversation(testDeviceId)

        fakeChatRepository.getMessagesForConversation(testDeviceId).test {
            val messages = awaitItem()
            assertTrue(messages.isEmpty())
            cancelAndIgnoreRemainingEvents()
        }
    }
}

// Test doubles

/** M6: the ViewModel only reads `peerId`, so this is all a leaving test needs. */
private class NamedIdentity(override val peerId: String) : LocalIdentity {
    override val fingerprint: String = peerId
    override fun sign(message: ByteArray): ByteArray = ByteArray(64)
}

class FakeBleController : BleController {
    private val _scannedDevices = MutableStateFlow<List<BleDevice>>(emptyList())
    override val scannedDevices: StateFlow<List<BleDevice>> = _scannedDevices

    private val _connectionState = MutableStateFlow(ConnectionState.Connected)
    override val connectionState: StateFlow<ConnectionState> = _connectionState

    private val _incomingMessages = MutableSharedFlow<PeerMessage>()
    override val incomingMessages: Flow<PeerMessage> = _incomingMessages

    private val _reconnectAttempt = MutableStateFlow(0)
    override val reconnectAttempt: StateFlow<Int> = _reconnectAttempt

    private val _rssi = MutableStateFlow<Int?>(null)
    override val rssi: StateFlow<Int?> = _rssi

    private val _connectedDeviceId = MutableStateFlow<String?>(null)
    override val connectedDeviceId: StateFlow<String?> = _connectedDeviceId

    private val _lastError = MutableStateFlow<String?>(null)
    override val lastError: StateFlow<String?> = _lastError

    var disconnectCalled = false
    var shouldFailSend = false
    val sentMessages = mutableListOf<String>()
    val sentConversationIds = mutableListOf<String?>()
    val sentReadReceipts = mutableListOf<String>()
    val typingSignals = mutableListOf<Boolean>()

    /** Makes the peer visible to a scan, which is what the chat's Connect waits for. */
    /**
     * Seen *now*: the chat waits for a fresh sighting, because a result left over from an
     * earlier scan used to satisfy that wait at once (device session 2026-12-26).
     */
    fun advertise(deviceId: String) {
        _scannedDevices.value = listOf(
            BleDevice(
                identifier = deviceId,
                name = null,
                rssi = -50,
                lastSeenAt = Clock.System.now().toEpochMilliseconds(),
            ),
        )
    }

    fun setConnectionState(state: ConnectionState) {
        _connectionState.value = state
    }

    /** A live link to somebody, without going through [connect]. */
    fun setConnectedTo(deviceId: String?) {
        _connectedDeviceId.value = deviceId
    }

    suspend fun emitIncomingMessage(message: PeerMessage) {
        _incomingMessages.emit(message)
    }

    override fun startScan() {}
    val scanHolds = mutableSetOf<String>()

    override fun setScanHold(holder: String, active: Boolean) {
        if (active) scanHolds += holder else scanHolds -= holder
    }

    override fun stopScan() {}
    override fun clearError() { _lastError.value = null }
    /** The name the chat asked for, so a test can check it went looking by identity too. */
    val connectNames = mutableListOf<String?>()

    override suspend fun connect(deviceId: String, advertisedName: String?) {
        connectCalls += deviceId
        connectNames += advertisedName
        connectFailure?.let { throw it }
        // Recorded at the moment of connecting: the hold must still be ours then, not only
        // before and after.
        scanHoldsWhenConnecting += scanHolds.toSet()
        _connectedDeviceId.value = deviceId
        _connectionState.value = ConnectionState.Connected
    }

    override suspend fun disconnect() {
        disconnectCalled = true
    }

    override fun disconnectIntentionally() {
        disconnectCalled = true
    }

    val autoReconnectCalls = mutableListOf<Boolean>()
    val connectCalls = mutableListOf<String>()

    /** What `connect` should throw, as kable's own handler does on a lost link. */
    var connectFailure: Exception? = null
    val scanHoldsWhenConnecting = mutableListOf<Set<String>>()

    override fun enableAutoReconnect(enabled: Boolean) { autoReconnectCalls += enabled }

    override suspend fun send(messageId: String, body: String, conversationId: String?) {
        if (shouldFailSend) throw Exception("Send failed")
        sentMessages.add(body)
        sentConversationIds.add(conversationId)
    }

    /** M4: what this fake was asked to catch up on, as (conversationId, since). */
    val groupSyncs = mutableListOf<Pair<String, Long>>()

    /** M6: the events this phone sent as a client. */
    val sentInteractions = mutableListOf<InteractionDraft>()

    override suspend fun sendInteraction(draft: InteractionDraft): Boolean {
        sentInteractions += draft
        return true
    }

    val namedTopics = mutableListOf<Pair<String, String?>>()

    override suspend fun sendGroupLeave(conversationId: String, memberId: String): Boolean = true

    override suspend fun sendConversationUpdate(conversationId: String, title: String?) {
        namedTopics += conversationId to title
    }

    override suspend fun sendGroupSync(conversationId: String, since: Long) {
        groupSyncs += conversationId to since
    }

    /** M4 step 4: the group each receipt named, if any, by message id. */
    val receiptGroups = mutableMapOf<String, String?>()

    override suspend fun sendReadReceipt(messageId: String, conversationId: String?) {
        sentReadReceipts.add(messageId)
        receiptGroups[messageId] = conversationId
    }

    override suspend fun sendTypingIndicator(isTyping: Boolean) {
        typingSignals.add(isTyping)
    }

    override fun release() {}
}

class FakeChatRepository : ChatRepository {
    private val _messages = MutableStateFlow<List<ChatMessage>>(emptyList())
    val insertedMessages = mutableListOf<ChatMessage>()
    val statusUpdates = mutableListOf<Pair<Long, DeliveryStatus>>()
    private var nextId = 1L

    override fun getMessagesForConversation(conversationId: String): Flow<List<ChatMessage>> = _messages

    override suspend fun insertMessage(message: ChatMessage): Long {
        val id = nextId++
        val messageWithId = message.copy(id = id)
        insertedMessages.add(messageWithId)
        _messages.value = _messages.value + messageWithId
        return id
    }

    override suspend fun updateMessageStatus(id: Long, status: DeliveryStatus) {
        statusUpdates.add(id to status)
    }

    override suspend fun insertIncomingMessage(message: ChatMessage): Boolean {
        insertMessage(message)
        return true
    }

    override suspend fun setGroupReadCount(messageUuid: String, readers: Int, members: Int) = Unit

    override suspend fun updateMessageStatusByUuid(messageUuid: String, status: DeliveryStatus, readAt: Long?) {}

    override suspend fun getMessageByUuid(messageUuid: String): ChatMessage? = null

    // Same rule as the DAO: inbound and not yet read.
    override suspend fun getUnreadMessages(conversationId: String): List<ChatMessage> =
        _messages.value.filter { it.conversationId == conversationId && !it.isFromLocalUser && it.readAt == null }

    override suspend fun markMessageAsRead(id: Long, readAt: Long) {
        _messages.value = _messages.value.map { if (it.id == id) it.copy(readAt = readAt) else it }
    }

    override suspend fun deleteMessagesForConversation(conversationId: String) {
        _messages.value = _messages.value.filterNot { it.conversationId == conversationId }
    }

    /** An inbound, unread message, which is what a read receipt is sent for. */
    fun setUnread(conversationId: String, uuid: String) {
        _messages.value = _messages.value + ChatMessage(
            id = _messages.value.size + 1L,
            conversationId = conversationId,
            message = "from them",
            isFromLocalUser = false,
            messageUuid = uuid,
        )
    }

    fun addMessage(message: ChatMessage) {
        _messages.value = _messages.value + message
    }
}

/** The conversation key is the transport id until a peer announces itself; that is enough here. */
class FakePeerDirectory(
    private val key: String,
    private val contact: Contact? = null,
    /** The key as it resolves over time: the address first, then the peer id. */
    private val keys: Flow<String>? = null,
) : PeerDirectory {
    override suspend fun remember(
        peerId: String,
        transportId: String,
        reachedAsServer: Boolean,
        displayName: String?,
    ) = Unit

    override suspend fun recordProtocol(peerId: String, protocol: PeerProtocol) = Unit
    override fun observeConversationKey(transportId: String): Flow<String> = keys ?: flowOf(key)
    override fun observeDisplayName(transportId: String): Flow<String?> = flowOf(null)
    override suspend fun nameOf(peerId: String): String? = null
    override suspend fun contactFor(peerId: String): Contact? = contacts.value

    override fun observeContact(id: String): Flow<Contact?> = contacts

    /** The contact as it changes: a peer's address is rewritten when it rotates (E2). */
    val contacts = MutableStateFlow(contact)
}

class FakeMessageQueue : MessageQueueRepository {
    private val queued = MutableStateFlow<List<PendingMessage>>(emptyList())

    /** Everything currently in the outbox, whatever conversation it belongs to. */
    val pending: List<PendingMessage> get() = queued.value

    /** Which conversation ids the outbox was drained for, in order. */
    val drainedFor = mutableListOf<String>()

    /** Puts an entry in [conversationId]'s outbox, in `"chatMessageId:uuid:text"` form. */
    fun enqueue(conversationId: String, message: String, id: Long = 1L) {
        queued.value = queued.value + PendingMessage(id, conversationId, message, createdAt = 0L)
    }

    override fun getPendingMessages(conversationId: String): Flow<List<PendingMessage>> = queued
    override fun getPendingCount(conversationId: String): Flow<Int> = queued.map { it.size }
    private var nextQueueId = 1L
    override suspend fun queueMessage(conversationId: String, message: String): Long {
        // It used to drop the entry and return 0, so no test could tell a queued message from
        // a lost one -- which is exactly what the peer-scoping fix had to distinguish.
        val id = nextQueueId++
        queued.value = queued.value + PendingMessage(id, conversationId, message, createdAt = 0L)
        return id
    }
    override suspend fun removeMessage(id: Long) {
        queued.value = queued.value.filterNot { it.id == id }
    }

    override suspend fun incrementRetryCount(id: Long) = Unit

    override suspend fun getMessagesToSend(conversationId: String): List<PendingMessage> {
        drainedFor += conversationId
        return queued.value.filter { it.conversationId == conversationId }
    }

    override suspend fun clearQueue(conversationId: String) = Unit
}
