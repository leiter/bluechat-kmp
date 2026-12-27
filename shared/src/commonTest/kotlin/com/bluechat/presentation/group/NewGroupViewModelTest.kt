package com.bluechat.presentation.group

import app.cash.turbine.test
import com.bluechat.data.identity.KeyPairIdentity
import com.bluechat.domain.model.ConversationKind
import com.bluechat.domain.model.PeerProtocol
import com.bluechat.presentation.device.FakeContactRepository
import com.bluechat.domain.conversation.GroupInvites
import com.bluechat.presentation.conversations.FakePeripheralServer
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

class NewGroupViewModelTest {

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
    private fun viewModel() = NewGroupViewModel(contacts, directory, identity, GroupInvites(server, directory))

    @Test
    fun `a contact whose build cannot join a group is not offered`() = runTest(testDispatcher) {
        // Ticking it would promise what the group cannot keep: to that build a group message is
        // a message in a conversation it has never heard of.
        contacts.addContact("anna", protocol = able)
        contacts.addContact("old-bob", protocol = unable)

        val state = loaded(viewModel())

        assertEquals(listOf("anna"), state.eligible.map { it.contactId })
        assertEquals(1, state.excluded, "the old build is counted - so the screen can say why")
    }

    @Test
    fun `nothing can be created until somebody is picked`() = runTest(testDispatcher) {
        contacts.addContact("anna", protocol = able)
        val viewModel = viewModel()

        assertFalse(loaded(viewModel).canCreate)

        viewModel.onToggle("anna")
        assertTrue(loaded(viewModel).canCreate)

        // Ticking twice is unticking.
        viewModel.onToggle("anna")
        assertFalse(loaded(viewModel).canCreate)
    }

    @Test
    fun `creating makes a group this phone hosts - with the others as members`() =
        runTest(testDispatcher) {
            contacts.addContact("anna", protocol = able)
        contacts.addContact("carl", protocol = able)
            val viewModel = viewModel()
            viewModel.onTitleChanged("  Hiking  ")
            viewModel.onToggle("anna")
            viewModel.onToggle("carl")

            viewModel.create()
            val state = loaded(viewModel)

            val group = directory.find(state.created!!)!!
            assertEquals(ConversationKind.Group, group.kind)
            assertEquals(identity.peerId, group.ownerId, "the phone that makes one hosts it")
            assertEquals(setOf("anna", "carl"), group.members.toSet(), "and is not its own member")
        }

    @Test
    fun `the group's id is reported once - for the caller to open it`() = runTest(testDispatcher) {
        contacts.addContact("anna", protocol = able)
        val viewModel = viewModel()
        viewModel.onToggle("anna")

        assertNull(loaded(viewModel).created, "nothing to open before it is made")
        viewModel.create()

        val created = loaded(viewModel).created
        assertEquals(directory.known.keys.single(), created)
    }

    @Test
    fun `members already connected are told as soon as the group is made`() = runTest(testDispatcher) {
        // Otherwise a group made with somebody standing right there does not reach them until
        // they have disconnected and come back (found on the devices).
        contacts.addContact("anna", protocol = able)
        val viewModel = viewModel()
        viewModel.onToggle("anna")

        viewModel.create()
        val created = loaded(viewModel).created

        assertEquals(listOf("anna" to created), server.invites)
    }

    private val able = PeerProtocol(version = 1, capabilities = setOf(PeerProtocol.GROUPS))

    /** A build that knows topics but not groups: M2's capability without M4's. */
    private val unable = PeerProtocol(version = 1, capabilities = setOf(PeerProtocol.CONVERSATIONS))

    private suspend fun loaded(viewModel: NewGroupViewModel): NewGroupUiState {
        var result: NewGroupUiState? = null
        viewModel.state.test {
            awaitItem()
            testDispatcher.scheduler.advanceUntilIdle()
            result = expectMostRecentItem()
            cancelAndIgnoreRemainingEvents()
        }
        return result!!
    }
}
