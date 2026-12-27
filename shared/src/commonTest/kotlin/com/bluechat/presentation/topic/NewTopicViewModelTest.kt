package com.bluechat.presentation.topic

import app.cash.turbine.test
import com.bluechat.data.identity.KeyPairIdentity
import com.bluechat.domain.model.ConversationKind
import com.bluechat.domain.model.PeerProtocol
import com.bluechat.domain.conversation.TopicNames
import com.bluechat.presentation.chat.FakeBleController
import com.bluechat.presentation.conversations.FakePeripheralServer
import com.bluechat.presentation.device.FakeContactRepository
import com.bluechat.testing.InMemoryConversationDirectory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Starting a topic from the app (M4 §4.3). */
class NewTopicViewModelTest {

    private val testDispatcher = StandardTestDispatcher()
    private lateinit var contacts: FakeContactRepository
    private val identity = KeyPairIdentity.generate()
    private val directory = InMemoryConversationDirectory(localPeerId = identity.peerId)

    @BeforeTest
    fun setup() {
        Dispatchers.setMain(testDispatcher)
        contacts = FakeContactRepository()
    }

    @AfterTest
    fun tearDown() = Dispatchers.resetMain()

    private val server = FakePeripheralServer()
    private val client = FakeBleController()
    private fun viewModel() = NewTopicViewModel(contacts, directory, identity, TopicNames(server, client))

    @Test
    fun `a contact whose build cannot keep two chats apart is not offered`() = runTest(testDispatcher) {
        // To that build a topic message is a message in the direct chat, so both sides read
        // as a muddle and they cannot answer into the topic (D9).
        contacts.addContact("anna", protocol = able)
        contacts.addContact("old-bob", protocol = PeerProtocol(version = 1, capabilities = emptySet()))

        val state = loaded(viewModel())

        assertEquals(listOf("anna"), state.eligible.map { it.contactId })
        assertEquals(1, state.excluded)
    }

    @Test
    fun `a topic needs a name`() = runTest(testDispatcher) {
        // Where a group's is optional: an unnamed topic is a second row with the same
        // person's name on it and nothing to tell them apart.
        contacts.addContact("anna", protocol = able)
        val viewModel = viewModel()

        viewModel.onSelect("anna")

        assertFalse(loaded(viewModel).canCreate)
    }

    @Test
    fun `a topic needs somebody to be with`() = runTest(testDispatcher) {
        val viewModel = viewModel()

        viewModel.onTitleChanged("Holiday planning")

        assertFalse(loaded(viewModel).canCreate)
    }

    @Test
    fun `picking the same person again clears the choice`() = runTest(testDispatcher) {
        contacts.addContact("anna", protocol = able)
        val viewModel = viewModel()

        viewModel.onSelect("anna")
        viewModel.onSelect("anna")

        assertNull(loaded(viewModel).selected)
    }

    @Test
    fun `starting one makes a named topic with that person`() = runTest(testDispatcher) {
        contacts.addContact("anna", transportId = "AA:BB", protocol = able)
        val viewModel = viewModel()
        viewModel.onSelect("anna")
        viewModel.onTitleChanged("Holiday planning")

        viewModel.create()
        val created = loaded(viewModel).created

        val made = directory.known.values.single()
        assertEquals(ConversationKind.Topic, made.kind)
        assertEquals("Holiday planning", made.title)
        assertEquals(listOf("anna"), made.members)
        assertEquals(made.conversationId, created?.conversationId)
        assertEquals("AA:BB", created?.peerAddress, "so it opens on their link, like the direct chat")
    }

    @Test
    fun `the name is trimmed`() = runTest(testDispatcher) {
        contacts.addContact("anna", protocol = able)
        val viewModel = viewModel()
        viewModel.onSelect("anna")
        viewModel.onTitleChanged("  Holiday planning  ")

        viewModel.create()
        loaded(viewModel)

        assertEquals("Holiday planning", directory.known.values.single().title)
    }

    @Test
    fun `a name of nothing but spaces is not a name`() = runTest(testDispatcher) {
        contacts.addContact("anna", protocol = able)
        val viewModel = viewModel()
        viewModel.onSelect("anna")

        viewModel.onTitleChanged("   ")

        assertFalse(loaded(viewModel).canCreate)
    }

    @Test
    fun `nothing is created before Start is pressed`() = runTest(testDispatcher) {
        contacts.addContact("anna", protocol = able)
        val viewModel = viewModel()

        viewModel.onSelect("anna")
        viewModel.onTitleChanged("Holiday planning")
        loaded(viewModel)

        assertTrue(directory.known.isEmpty())
    }

    @Test
    fun `somebody already connected is told the name at once`() = runTest(testDispatcher) {
        // Otherwise a topic started with somebody standing right there stays nameless to them
        // until they have been away and come back -- what #37 was for groups.
        contacts.addContact("anna", protocol = able)
        val viewModel = viewModel()
        viewModel.onSelect("anna")
        viewModel.onTitleChanged("Holiday planning")

        viewModel.create()
        val created = loaded(viewModel).created

        assertEquals(
            listOf(Triple("anna", created!!.conversationId, "Holiday planning")),
            server.namedTopics.toList(),
        )
    }

    @Test
    fun `the name sent is the trimmed one`() = runTest(testDispatcher) {
        contacts.addContact("anna", protocol = able)
        val viewModel = viewModel()
        viewModel.onSelect("anna")
        viewModel.onTitleChanged("  Holiday planning  ")

        viewModel.create()
        loaded(viewModel)

        assertEquals("Holiday planning", server.namedTopics.single().third)
    }

    private suspend fun loaded(viewModel: NewTopicViewModel): NewTopicUiState {
        var result: NewTopicUiState? = null
        viewModel.state.test {
            awaitItem()
            // Without this the combine with the contacts flow has not run, and every
            // assertion reads the initial state instead.
            testDispatcher.scheduler.advanceUntilIdle()
            result = expectMostRecentItem()
            cancelAndIgnoreRemainingEvents()
        }
        return result!!
    }

    private val able = PeerProtocol(version = 1, capabilities = setOf(PeerProtocol.CONVERSATIONS))
}
