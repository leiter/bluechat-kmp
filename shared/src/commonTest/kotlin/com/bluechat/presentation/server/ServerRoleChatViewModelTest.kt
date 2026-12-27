package com.bluechat.presentation.server

import com.bluechat.testing.InMemoryConversationDirectory
import com.bluechat.domain.messaging.MessageSender
import com.bluechat.presentation.conversations.FakeConversationRepository
import com.bluechat.presentation.chat.ChatViewModel
import com.bluechat.presentation.chat.FakeBleController
import com.bluechat.presentation.chat.FakeMessageQueue

import com.bluechat.domain.model.ChatMessage
import com.bluechat.domain.model.Contact
import com.bluechat.domain.model.PeerProtocol
import com.bluechat.domain.notification.ConversationVisibility
import com.bluechat.domain.repository.PeerDirectory
import com.bluechat.presentation.chat.FakeChatRepository
import com.bluechat.presentation.conversations.FakePeripheralServer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import com.bluechat.domain.model.ConnectionState
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import app.cash.turbine.test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** C3: the server acknowledges what a client sent, while the conversation is on screen. */
@OptIn(ExperimentalCoroutinesApi::class)
class ServerRoleChatViewModelTest {

    private val dispatcher = StandardTestDispatcher()
    private val server = FakePeripheralServer()
    private val chat = FakeChatRepository()
    private val visibility = ConversationVisibility()

    private val clientAddress = "AA:01"
    private val peerId = "alice"

    @BeforeTest
    fun setup() = Dispatchers.setMain(dispatcher)

    @AfterTest
    fun tearDown() = Dispatchers.resetMain()

    private fun createViewModel(
        topicId: String? = null,
        capabilities: Set<String> = setOf(PeerProtocol.CONVERSATIONS),
    ): ChatViewModel {
        val peers = SinglePeerDirectory(peerId, capabilities)
        // The topic's member is the client: that is whose build the sender checks (D9).
        val directory = InMemoryConversationDirectory(peers).apply { topicId?.let { seedTopic(it, peerId) } }
        return ChatViewModel(
            transportId = clientAddress,
            bleController = FakeBleController(),
            server = server,
            chatRepository = chat,
            peerDirectory = peers,
            messageQueueRepository = FakeMessageQueue(),
            conversationVisibility = visibility,
            topicId = topicId,
            sender = MessageSender(chat, FakeMessageQueue(), FakeBleController(), server, FakeConversationRepository(), directory, peers),
        )
    }

    @Test
    fun `in a topic - a reply is stored there and goes to the client with the topic's id - M2`() = runTest {
        server.setClients(clientAddress)
        val viewModel = createViewModel(topicId = "topic-1")

        viewModel.sendMessage("sure")
        dispatcher.scheduler.advanceUntilIdle()

        assertEquals(listOf(Triple<String, String, String?>(clientAddress, "sure", "topic-1")), server.sentTo)
        assertEquals("topic-1", chat.insertedMessages.single().conversationId)
    }

    @Test
    fun `in a topic - a client on a pre-M2 build is sent nothing - D9`() = runTest {
        server.setClients(clientAddress)
        val viewModel = createViewModel(topicId = "topic-1", capabilities = setOf(PeerProtocol.SEALED))

        viewModel.sendMessage("sure")
        dispatcher.scheduler.advanceUntilIdle()

        // It would have been filed in their direct chat, so it does not go at all.
        assertEquals(emptyList(), server.sentTo)
        assertEquals(emptyList(), chat.insertedMessages)
    }

    private fun inbound(uuid: String) = ChatMessage(
        conversationId = peerId,
        message = "from client",
        isFromLocalUser = false,
        messageUuid = uuid,
    )

    @Test
    fun `the indicator says away while the client is not connected`() = runTest {
        // Since #19 this screen opens for a client of ours whether or not it is connected, so
        // it must be able to say so. It used to report connected unconditionally.
        //
        // Asserted on `connectionState`, because that is what the top bar reads. This used to
        // check an `isConnected` field that nothing displayed, so it passed while the screen
        // went on claiming "Connected" (device session 2026-12-26).
        server.setClients()
        val viewModel = createViewModel()

        viewModel.state.test {
            awaitItem()
            dispatcher.scheduler.advanceUntilIdle()
            assertEquals(ConnectionState.Disconnected, expectMostRecentItem().connectionState)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `the indicator says connected while the client is in the server's client list`() = runTest {
        server.setClients(clientAddress)
        val viewModel = createViewModel()

        viewModel.state.test {
            awaitItem()
            dispatcher.scheduler.advanceUntilIdle()
            assertEquals(ConnectionState.Connected, expectMostRecentItem().connectionState)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `opening the conversation acknowledges and marks read what the client sent`() = runTest {
        chat.addMessage(inbound("m1").copy(id = 1))
        chat.addMessage(inbound("m2").copy(id = 2))
        chat.addMessage(
            ChatMessage(id = 3, conversationId = peerId, message = "mine", isFromLocalUser = true, messageUuid = "m3"),
        )
        val viewModel = createViewModel()

        viewModel.onVisibilityChanged(true)
        dispatcher.scheduler.advanceUntilIdle()

        // Addressed to the peer, not the link: the receipt has to reach them wherever they
        // are reached now, and the address this screen was opened with may be stale (#27).
        assertEquals(listOf(peerId to "m1", peerId to "m2"), server.sentReadReceipts)
        assertTrue(chat.getUnreadMessages(peerId).isEmpty())
        assertEquals(peerId, visibility.visible.value)
    }

    @Test
    fun `the chat follows its client to a rotated address - defect 27`() = runTest {
        // The screen was opened at clientAddress; the client dropped and came back on a new
        // one. It is the same person, and the server's list says so. Keyed on the address,
        // this screen said "Not connected" about a client sitting in that very list, lost its
        // title, and filed what was typed under the dead address (device session 2026-12-27).
        server.setClientsAt("BB:02" to peerId)
        val viewModel = createViewModel()

        viewModel.state.test {
            awaitItem()
            dispatcher.scheduler.advanceUntilIdle()
            assertEquals(ConnectionState.Connected, expectMostRecentItem().connectionState)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `a message is addressed to the peer - not to the address the screen was opened with`() = runTest {
        server.setClientsAt("BB:02" to peerId)
        val viewModel = createViewModel()
        dispatcher.scheduler.advanceUntilIdle()

        viewModel.sendMessage("over here")
        dispatcher.scheduler.advanceUntilIdle()

        // The peer id, which the server resolves to whichever link it is on now. Addressed by
        // clientAddress the send would have failed, and the message been filed under a dead
        // address as a conversation of its own.
        assertEquals(listOf(Triple(peerId, "over here", null as String?)), server.sentTo)
    }

    @Test
    fun `nothing is acknowledged while the screen is not visible`() = runTest {
        chat.addMessage(inbound("m1").copy(id = 1))
        createViewModel()
        dispatcher.scheduler.advanceUntilIdle()

        assertTrue(server.sentReadReceipts.isEmpty())
        assertEquals(1, chat.getUnreadMessages(peerId).size)
    }

    @Test
    fun `a message arriving while visible is acknowledged - one after leaving is not`() = runTest {
        val viewModel = createViewModel()
        viewModel.onVisibilityChanged(true)
        dispatcher.scheduler.advanceUntilIdle()

        chat.addMessage(inbound("live").copy(id = 1))
        dispatcher.scheduler.advanceUntilIdle()
        assertEquals(listOf(peerId to "live"), server.sentReadReceipts)

        viewModel.onVisibilityChanged(false)
        dispatcher.scheduler.advanceUntilIdle()
        chat.addMessage(inbound("later").copy(id = 2))
        dispatcher.scheduler.advanceUntilIdle()

        assertEquals(listOf(peerId to "live"), server.sentReadReceipts)
        assertNotNull(chat.getUnreadMessages(peerId).singleOrNull { it.messageUuid == "later" })
        assertNull(visibility.visible.value)
    }
}

/**
 * A directory that already knows the one peer on this connection, and what its build can
 * receive ([capabilities], M2's `conversations` by default).
 */
private class SinglePeerDirectory(
    private val peerId: String,
    private val capabilities: Set<String> = setOf(PeerProtocol.CONVERSATIONS),
) : PeerDirectory {
    override suspend fun remember(
        peerId: String,
        transportId: String,
        reachedAsServer: Boolean,
        displayName: String?,
    ) {}
    override suspend fun recordProtocol(peerId: String, protocol: PeerProtocol) = Unit
    override fun observeConversationKey(transportId: String): Flow<String> = flowOf(peerId)
    override fun observeDisplayName(transportId: String): Flow<String?> = flowOf("Alice")
    override suspend fun nameOf(peerId: String): String? = "Alice"
    override fun observeContact(id: String): Flow<Contact?> = flowOf(contactOf())

    private fun contactOf(): Contact = Contact(
        contactId = peerId,
        announcedName = "Alice",
        nickname = null,
        lastTransportId = peerId,
        // This whole file is the chat screen in the server role, which on a device is what
        // the contact records the moment the client's connection comes up.
        reachedAsServer = true,
        firstSeenAt = 0L,
        lastSeenAt = 0L,
        protocol = PeerProtocol(PeerProtocol.VERSION, capabilities),
    )

    override suspend fun contactFor(peerId: String): Contact? = contactOf()
}
