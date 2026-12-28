package com.bluechat.presentation.conversations

import com.bluechat.domain.interaction.InteractionDraft
import kotlin.test.assertNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import com.bluechat.domain.messaging.MessageIntake
import app.cash.turbine.test
import com.bluechat.domain.model.Conversation
import com.bluechat.domain.presence.Presence
import com.bluechat.domain.presence.PresenceTracker
import com.bluechat.presentation.device.FakeBleController
import com.bluechat.presentation.device.FakeContactRepository
import com.bluechat.domain.model.ConnectedClient
import com.bluechat.domain.model.PeerMessage
import com.bluechat.domain.model.ServerState
import com.bluechat.domain.model.RadioState
import com.bluechat.data.ble.FixedBluetoothRadio
import com.bluechat.domain.repository.BlePeripheralServer
import com.bluechat.domain.repository.ConversationRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class ConversationsViewModelTest {

    private val testDispatcher = StandardTestDispatcher()
    private lateinit var repository: FakeConversationRepository
    private lateinit var server: FakePeripheralServer

    @BeforeTest
    fun setup() {
        Dispatchers.setMain(testDispatcher)
        repository = FakeConversationRepository()
        server = FakePeripheralServer()
    }

    private val bleController = FakeBleController()
    private val contacts = FakeContactRepository()

    private fun createViewModel() = ConversationsViewModel(
        conversationRepository = repository,
        server = server,
        presenceTracker = PresenceTracker(bleController, server, contacts, tickMillis = 0),
        bleController = bleController,
        intake = intake,
        radio = radio,
    )

    private val radio = FixedBluetoothRadio()

    private val intake = object : MessageIntake {
        override val lastError = MutableStateFlow<String?>(null)
    }

    @AfterTest
    fun tearDown() = Dispatchers.resetMain()

    /** The state as the screen sees it, with something collecting it. */
    private fun TestScope.shownState(viewModel: ConversationsViewModel): () -> ConversationsUiState {
        backgroundScope.launch { viewModel.state.collect {} }
        return {
            testDispatcher.scheduler.advanceUntilIdle()
            viewModel.state.value
        }
    }

    @Test
    fun `a failed message intake shows on the chat list - ahead of other errors`() = runTest {
        val viewModel = createViewModel()
        val state = shownState(viewModel)
        assertNull(state().errorMessage)

        server.lastError.value = "Advertising failed"
        assertEquals("Advertising failed", state().errorMessage)

        intake.lastError.value = "Could not process an incoming message: disk full"
        assertEquals("Could not process an incoming message: disk full", state().errorMessage)
    }

    @Test
    fun `while Bluetooth is off the banner says so - and the message goes when it is back`() = runTest {
        val viewModel = createViewModel()
        val state = shownState(viewModel)
        server.lastError.value = "Advertising failed"

        radio.state.value = RadioState.Off
        assertEquals(RadioState.Off.problem, state().errorMessage)

        // Nobody has to retire it: it is derived from the radio. What was there before is back.
        radio.state.value = RadioState.On
        assertEquals("Advertising failed", state().errorMessage)
    }

    @Test
    fun `a lost message still outranks Bluetooth being off`() = runTest {
        val viewModel = createViewModel()
        val state = shownState(viewModel)
        radio.state.value = RadioState.Unauthorized
        assertEquals(RadioState.Unauthorized.problem, state().errorMessage)

        intake.lastError.value = "Could not process an incoming message: disk full"
        assertEquals("Could not process an incoming message: disk full", state().errorMessage)
    }

    @Test
    fun `a dismissed Bluetooth-off comes back the next time Bluetooth goes off`() = runTest {
        val viewModel = createViewModel()
        val state = shownState(viewModel)
        radio.state.value = RadioState.Off
        viewModel.dismissError()
        assertNull(state().errorMessage)

        radio.state.value = RadioState.On
        assertNull(state().errorMessage)
        radio.state.value = RadioState.Off
        assertEquals(RadioState.Off.problem, state().errorMessage)
    }

    @Test
    fun `a dismissed error stays hidden until a different one comes`() = runTest {
        val viewModel = createViewModel()
        val state = shownState(viewModel)
        intake.lastError.value = "first problem"
        assertEquals("first problem", state().errorMessage)

        viewModel.dismissError()
        assertNull(state().errorMessage)

        intake.lastError.value = "second problem"
        assertEquals("second problem", state().errorMessage)
    }

    @Test
    fun `a dismissal lapses once the error it silenced has cleared`() = runTest {
        // Defect #20: the dismissal is keyed on the text, so the *same* message after a
        // recovery used to stay hidden for the life of the ViewModel. "Bluetooth is off" is
        // exactly the error a user dismisses once and needs to see again.
        val viewModel = createViewModel()
        val state = shownState(viewModel)
        server.lastError.value = "Bluetooth is off. Turn it on to keep the server running."
        viewModel.dismissError()
        assertNull(state().errorMessage)

        // The radio comes back and the server recovers.
        server.lastError.value = null
        assertNull(state().errorMessage)

        // It goes off again: a new problem, even though it reads the same.
        server.lastError.value = "Bluetooth is off. Turn it on to keep the server running."
        assertEquals(
            "Bluetooth is off. Turn it on to keep the server running.",
            state().errorMessage,
        )
    }

    @Test
    fun `a dismissal still holds while the error it silenced is current`() = runTest {
        // The other half of #20: letting a dismissal lapse must not make it lapse early.
        val viewModel = createViewModel()
        val state = shownState(viewModel)
        intake.lastError.value = "still broken"
        viewModel.dismissError()
        assertNull(state().errorMessage)

        // An unrelated source reports nothing; the dismissed error is still the current one.
        server.lastError.value = null
        assertNull(state().errorMessage)
    }

    @Test
    fun `the chat list holds the scan only while it is visible`() = runTest {
        val viewModel = createViewModel()

        viewModel.onVisibilityChanged(true)
        assertEquals(setOf("presence:conversations"), bleController.scanHolds)

        viewModel.onVisibilityChanged(false)
        assertTrue(bleController.scanHolds.isEmpty())
    }

    @Test
    fun `the group thread counts as connected while any client is connected`() = runTest {
        repository.set(conversation(Conversation.BROADCAST_ID).copy(isGroup = true))
        server.setClients("AA:01")
        val viewModel = createViewModel()
        testDispatcher.scheduler.advanceUntilIdle()

        viewModel.state.test {
            awaitItem() // stateIn default
            val state = awaitItem()
            val group = state.conversations.single()
            assertEquals(Presence.Connected, state.presenceOf(group))
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `archived conversations are hidden from the main list but counted`() = runTest {
        repository.set(
            conversation("a", lastMessageAt = 200),
            conversation("b", lastMessageAt = 100, isArchived = true),
        )
        val viewModel = createViewModel()
        testDispatcher.scheduler.advanceUntilIdle()

        viewModel.state.test {
            awaitItem() // stateIn default
            val state = awaitItem()
            assertEquals(listOf("a"), state.visibleConversations.map { it.conversationId })
            assertEquals(1, state.archivedCount)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `toggling the archive view swaps which conversations are listed`() = runTest {
        repository.set(
            conversation("a", lastMessageAt = 200),
            conversation("b", lastMessageAt = 100, isArchived = true),
        )
        val viewModel = createViewModel()
        testDispatcher.scheduler.advanceUntilIdle()

        viewModel.toggleShowArchived()

        viewModel.state.test {
            awaitItem() // stateIn's initial default
            // The upstream only runs once there is a collector (WhileSubscribed), so the work
            // has to be advanced from inside test {} -- advancing before subscribing does
            // nothing and leaves the default in place.
            testDispatcher.scheduler.advanceUntilIdle()

            val state = expectMostRecentItem()
            assertTrue(state.showArchived)
            assertEquals(listOf("b"), state.visibleConversations.map { it.conversationId })
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `an empty list is not reported as empty until the first read arrives`() = runTest {
        val viewModel = createViewModel()

        // Before anything is emitted, "no chats yet" must not be shown -- that is a loading
        // state wearing an empty state's clothes.
        assertFalse(viewModel.state.value.isLoaded)
        assertFalse(viewModel.state.value.isEmpty)

        viewModel.state.test {
            awaitItem() // stateIn's initial default, still unloaded
            testDispatcher.scheduler.advanceUntilIdle()

            val state = expectMostRecentItem()
            assertTrue(state.isLoaded)
            assertTrue(state.isEmpty)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `pin mute and archive reach the repository`() = runTest {
        repository.set(conversation("a"))
        val viewModel = createViewModel()
        testDispatcher.scheduler.advanceUntilIdle()

        viewModel.togglePinned("a", true)
        viewModel.toggleMuted("a", true)
        viewModel.setArchived("a", true)
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(true, repository.find("a")?.isPinned)
        assertEquals(true, repository.find("a")?.isMuted)
        assertEquals(true, repository.find("a")?.isArchived)
    }

    @Test
    fun `unread totals are surfaced for an app level badge`() = runTest {
        repository.set(
            conversation("a", unreadCount = 2),
            conversation("b", unreadCount = 3),
        )
        val viewModel = createViewModel()
        testDispatcher.scheduler.advanceUntilIdle()

        viewModel.state.test {
            awaitItem()
            assertEquals(5, awaitItem().totalUnread)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `a conversation with a peer connected to our server is server side`() = runTest {
        // The peer dialled us, so a reply has to go out through the peripheral role. Routing
        // it to the client screen renders the history and then fails every send.
        repository.set(conversation("peer-1", peerTransportId = "AA:BB:CC:DD:EE:FF"))
        server.setClients("AA:BB:CC:DD:EE:FF")
        val viewModel = createViewModel()

        viewModel.state.test {
            awaitItem()
            testDispatcher.scheduler.advanceUntilIdle()
            val state = expectMostRecentItem()
            assertTrue(state.isServerSide(state.visibleConversations.first()))
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `a client of ours stays server side while it is away`() = runTest {
        // Defect #19: the role used to be read off the live client list, so a client that had
        // merely stepped away opened the central-role screen -- which has no link to it and
        // never will, so every reply typed there was queued for a drain that cannot come.
        repository.set(
            conversation(
                "peer-1",
                peerTransportId = "AA:BB:CC:DD:EE:FF",
                peerReachedAsServer = true,
            )
        )
        server.setClients()
        val viewModel = createViewModel()

        viewModel.state.test {
            awaitItem()
            testDispatcher.scheduler.advanceUntilIdle()
            val state = expectMostRecentItem()
            assertTrue(state.isServerSide(state.visibleConversations.first()))
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `a peer we dialled stays client side even while it is connected to our server`() = runTest {
        // Both roles can be live at once. The recorded role is the one that last carried
        // traffic, so it decides; being in the client list as well does not override it.
        repository.set(
            conversation(
                "peer-1",
                peerTransportId = "AA:BB:CC:DD:EE:FF",
                peerReachedAsServer = false,
            )
        )
        server.setClients("AA:BB:CC:DD:EE:FF")
        val viewModel = createViewModel()

        viewModel.state.test {
            awaitItem()
            testDispatcher.scheduler.advanceUntilIdle()
            val state = expectMostRecentItem()
            assertFalse(state.isServerSide(state.visibleConversations.first()))
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `a peer with no recorded role falls back to the live client list`() = runTest {
        // Only a peer we have never completed a connection with has no role, and then the
        // live list is the best guess there is.
        repository.set(conversation("peer-1", peerTransportId = "AA:BB:CC:DD:EE:FF"))
        server.setClients()
        val viewModel = createViewModel()

        viewModel.state.test {
            awaitItem()
            testDispatcher.scheduler.advanceUntilIdle()
            val state = expectMostRecentItem()
            assertFalse(state.isServerSide(state.visibleConversations.first()))
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `a conversation with no known transport is never server side`() = runTest {
        // The group thread and never-identified peers have no address to match.
        repository.set(conversation("broadcast", peerTransportId = null))
        server.setClients("AA:BB:CC:DD:EE:FF")
        val viewModel = createViewModel()

        viewModel.state.test {
            awaitItem()
            testDispatcher.scheduler.advanceUntilIdle()
            val state = expectMostRecentItem()
            assertFalse(state.isServerSide(state.visibleConversations.first()))
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `deleting a conversation removes it from the list`() = runTest {
        repository.set(conversation("a"), conversation("b"))
        val viewModel = createViewModel()

        viewModel.delete("a")
        testDispatcher.scheduler.advanceUntilIdle()

        viewModel.state.test {
            awaitItem()
            testDispatcher.scheduler.advanceUntilIdle()
            val state = expectMostRecentItem()
            assertEquals(listOf("b"), state.visibleConversations.map { it.conversationId })
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `deleting an archived conversation also removes it from the archive`() = runTest {
        // The archive is the same list filtered, so a delete has to clear it from both views
        // rather than only the one the user was looking at.
        repository.set(conversation("a", isArchived = true))
        val viewModel = createViewModel()
        viewModel.toggleShowArchived()

        viewModel.delete("a")
        testDispatcher.scheduler.advanceUntilIdle()

        viewModel.state.test {
            awaitItem()
            testDispatcher.scheduler.advanceUntilIdle()
            val state = expectMostRecentItem()
            assertTrue(state.visibleConversations.isEmpty())
            assertEquals(0, state.archivedCount)
            cancelAndIgnoreRemainingEvents()
        }
    }

    private fun conversation(
        id: String,
        lastMessageAt: Long = 0L,
        unreadCount: Int = 0,
        isArchived: Boolean = false,
        peerTransportId: String? = null,
        peerReachedAsServer: Boolean? = null,
    ) = Conversation(
        conversationId = id,
        title = id,
        lastMessageAt = lastMessageAt,
        preview = "hello",
        previewIsFromLocalUser = false,
        unreadCount = unreadCount,
        isGroup = false,
        isKnownContact = true,
        peerTransportId = peerTransportId,
        peerReachedAsServer = peerReachedAsServer,
        isBlocked = false,
        isPinned = false,
        isMuted = false,
        isArchived = isArchived,
    )
}

class FakeConversationRepository : ConversationRepository {
    private val _conversations = MutableStateFlow<List<Conversation>>(emptyList())

    fun set(vararg conversations: Conversation) {
        _conversations.value = conversations.toList()
    }

    fun find(id: String) = _conversations.value.find { it.conversationId == id }

    override fun observeAll(): Flow<List<Conversation>> = _conversations

    override fun observeTotalUnread(): Flow<Int> =
        _conversations.map { list -> list.sumOf { it.unreadCount } }

    override suspend fun markRead(conversationId: String) {
        update(conversationId) { it.copy(unreadCount = 0) }
    }

    override suspend fun setPinned(conversationId: String, pinned: Boolean) {
        update(conversationId) { it.copy(isPinned = pinned) }
    }

    override suspend fun setMuted(conversationId: String, muted: Boolean) {
        update(conversationId) { it.copy(isMuted = muted) }
    }

    override suspend fun setArchived(conversationId: String, archived: Boolean) {
        update(conversationId) { it.copy(isArchived = archived) }
    }

    override suspend fun isMuted(conversationId: String): Boolean = find(conversationId)?.isMuted == true

    override suspend fun delete(conversationId: String) {
        _conversations.value = _conversations.value.filterNot { it.conversationId == conversationId }
    }

    private fun update(id: String, transform: (Conversation) -> Conversation) {
        _conversations.value = _conversations.value.map {
            if (it.conversationId == id) transform(it) else it
        }
    }
}

class FakePeripheralServer : BlePeripheralServer {
    private val _connectedClients = MutableStateFlow<List<ConnectedClient>>(emptyList())
    override val connectedClients: StateFlow<List<ConnectedClient>> = _connectedClients
    private val _serverState = MutableStateFlow(ServerState.Advertising)
    override val serverState: StateFlow<ServerState> = _serverState
    fun setServerState(state: ServerState) { _serverState.value = state }
    private val _incomingMessages = MutableSharedFlow<PeerMessage>()
    override val incomingMessages: Flow<PeerMessage> = _incomingMessages

    suspend fun emitIncomingMessage(message: PeerMessage) {
        _incomingMessages.emit(message)
    }

    /** Clients reached at an address, identified by themselves; see [ConnectedClient]. */
    fun setClients(vararg identifiers: String) {
        _connectedClients.value = identifiers.map { ConnectedClient(it, null, peerId = it) }
    }

    /** Clients whose address and identity differ, as they do once an address has rotated. */
    fun setClientsAt(vararg clients: Pair<String, String?>) {
        _connectedClients.value = clients.map { (address, peer) -> ConnectedClient(address, null, peerId = peer) }
    }

    override val lastError = MutableStateFlow<String?>(null)

    var startCount = 0
        private set
    var stopCount = 0
        private set
    override fun startAdvertising() { startCount++ }
    override fun stopAdvertising() { stopCount++ }
    /** Peer id, body and conversation id of every message sent to one client. */
    val sentTo = mutableListOf<Triple<String, String, String?>>()
    override suspend fun sendTo(peerId: String, messageId: String, body: String, conversationId: String?) {
        check(_connectedClients.value.any { it.peerId == peerId }) { "$peerId is not connected" }
        sentTo += Triple(peerId, body, conversationId)
    }
    /** Bodies handed to [sendToAll], and how many clients the next one reaches. */
    val sentToAll = mutableListOf<String>()
    var sendToAllReaches = 0
    override suspend fun sendToAll(messageId: String, body: String): Int {
        sentToAll += body
        return sendToAllReaches
    }

    /** (peerId, messageId) of every read receipt sent. */
    val sentReadReceipts = mutableListOf<Pair<String, String>>()

    /** M4: what was sent to a group here, as (conversationId, body). */
    val groupSends = mutableListOf<Pair<String, String>>()

    override suspend fun sendToGroup(conversationId: String, messageId: String, body: String): Int {
        groupSends += conversationId to body
        return 1
    }

    /** M6: events this phone sent as the server, as (peerId or null for a group, draft). */
    val sentInteractions = mutableListOf<Pair<String?, InteractionDraft>>()

    override suspend fun announceDeparture(conversationId: String, memberId: String) = Unit

    override suspend fun sendInteractionToGroup(draft: InteractionDraft): Int {
        sentInteractions += null to draft
        return 1
    }

    override suspend fun sendInteractionTo(peerId: String, draft: InteractionDraft) {
        sentInteractions += peerId to draft
    }

    /** M4: invites sent from here, as (peerId, conversationId). */
    val invites = mutableListOf<Pair<String, String>>()

    override suspend fun sendGroupRead(
        peerId: String,
        conversationId: String,
        messageId: String,
        readers: Int,
        members: Int,
    ) = Unit

    /** M4 §4.3: topic names sent, as (peer, conversation, title). */
    val namedTopics = mutableListOf<Triple<String, String, String?>>()

    override suspend fun sendConversationUpdate(peerId: String, conversationId: String, title: String?) {
        namedTopics += Triple(peerId, conversationId, title)
    }

    override suspend fun sendGroupInvite(
        peerId: String,
        conversationId: String,
        title: String?,
        members: List<String>,
    ) {
        invites += peerId to conversationId
    }

    override suspend fun sendReadReceipt(peerId: String, messageId: String, conversationId: String?) {
        sentReadReceipts += peerId to messageId
    }
    override fun release() {}
}
