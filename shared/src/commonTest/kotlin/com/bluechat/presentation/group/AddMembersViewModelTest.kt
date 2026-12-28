package com.bluechat.presentation.group

import app.cash.turbine.test
import com.bluechat.data.identity.KeyPairIdentity
import com.bluechat.domain.conversation.GroupInvites
import com.bluechat.domain.model.Contact
import com.bluechat.domain.model.PeerProtocol
import com.bluechat.domain.repository.PeerDirectory
import com.bluechat.presentation.conversations.FakePeripheralServer
import com.bluechat.presentation.device.FakeContactRepository
import com.bluechat.testing.InMemoryConversationDirectory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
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
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Adding people to a group this phone hosts (M4 §4.3). */
class AddMembersViewModelTest {

    private val testDispatcher = StandardTestDispatcher()
    private lateinit var contacts: FakeContactRepository
    private val identity = KeyPairIdentity.generate()
    private val peers = ContactsAsPeers { contacts }

    /**
     * With a peer directory, so the capability rule is really applied: without one the fake
     * directory adds anybody, and a test of what a downgraded build may join would pass either
     * way.
     */
    private val directory = InMemoryConversationDirectory(peers, localPeerId = identity.peerId)
    private val server = FakePeripheralServer()

    @BeforeTest
    fun setup() {
        Dispatchers.setMain(testDispatcher)
        contacts = FakeContactRepository()
    }

    @AfterTest
    fun tearDown() = Dispatchers.resetMain()

    private fun viewModel(groupId: String = GROUP) =
        AddMembersViewModel(groupId, contacts, directory, GroupInvites(server, directory))

    @Test
    fun `somebody already in the group is not offered again`() = runTest(testDispatcher) {
        // Ticking a member a second time would promise a change that addToGroup makes nothing
        // of, and the screen would look as though it had not worked.
        directory.seedGroup(GROUP, hostId = identity.peerId, members = listOf("anna"))
        contacts.addContact("anna", protocol = able)
        contacts.addContact("bob", protocol = able)

        val state = loaded(viewModel())

        assertEquals(listOf("bob"), state.eligible.map { it.contactId })
        assertEquals(setOf("anna"), state.alreadyIn, "so the screen can say how many are in")
    }

    @Test
    fun `a contact whose build cannot join a group is not offered`() = runTest(testDispatcher) {
        directory.seedGroup(GROUP, hostId = identity.peerId, members = listOf("anna"))
        contacts.addContact("bob", protocol = able)
        contacts.addContact("old-cara", protocol = unable)

        val state = loaded(viewModel())

        assertEquals(listOf("bob"), state.eligible.map { it.contactId })
        assertEquals(1, state.excluded)
    }

    @Test
    fun `nobody can be added until somebody is picked`() = runTest(testDispatcher) {
        directory.seedGroup(GROUP, hostId = identity.peerId, members = listOf("anna"))
        contacts.addContact("bob", protocol = able)
        val viewModel = viewModel()

        assertFalse(loaded(viewModel).canAdd)
        viewModel.onToggle("bob")
        assertTrue(loaded(viewModel).canAdd)
        // And picking the same person again puts them back: the row is a toggle.
        viewModel.onToggle("bob")
        assertFalse(loaded(viewModel).canAdd)
    }

    @Test
    fun `adding tells everyone and not only the newcomer`() = runTest(testDispatcher) {
        // The half that is easy to forget. A member who never hears of the new membership
        // refuses the newcomer's relayed messages, because a group message is accepted from a
        // member and from nobody else.
        directory.seedGroup(GROUP, hostId = identity.peerId, members = listOf("anna"))
        contacts.addContact("anna", protocol = able)
        contacts.addContact("bob", protocol = able)
        val viewModel = viewModel()
        loaded(viewModel)

        viewModel.onToggle("bob")
        viewModel.add()
        val state = loaded(viewModel)

        assertEquals(1, state.added)
        assertEquals(
            listOf("anna", "bob"),
            server.invites.filter { it.second == GROUP }.map { it.first }.sorted(),
        )
    }

    @Test
    fun `the membership grows rather than being replaced`() = runTest(testDispatcher) {
        directory.seedGroup(GROUP, hostId = identity.peerId, members = listOf("anna"))
        contacts.addContact("bob", protocol = able)
        val viewModel = viewModel()
        loaded(viewModel)

        viewModel.onToggle("bob")
        viewModel.add()
        loaded(viewModel)

        assertEquals(
            listOf("anna", "bob"),
            assertNotNull(directory.find(GROUP)).members.sorted(),
        )
    }

    @Test
    fun `a group this phone does not host has nothing to edit`() = runTest(testDispatcher) {
        // Only the owner changes a conversation. Reached if the group is gone, or if a route
        // ever names a group we are merely a member of.
        directory.seedGroup(GROUP, hostId = "anna", members = listOf("anna"))
        contacts.addContact("bob", protocol = able)

        val state = loaded(viewModel())

        assertNotNull(state.error)
        assertTrue(state.alreadyIn.isEmpty())
    }

    @Test
    fun `a failed add is said rather than looking like it worked`() = runTest(testDispatcher) {
        // Every contact downgraded since the list was drawn: addToGroup drops them all and
        // returns nothing, so there is no membership to announce.
        directory.seedGroup(GROUP, hostId = identity.peerId, members = listOf("anna"))
        contacts.addContact("old-cara", protocol = unable)
        val viewModel = viewModel()
        loaded(viewModel)

        viewModel.onToggle("old-cara")
        viewModel.add()
        val state = loaded(viewModel)

        assertNotNull(state.error)
        assertNull(state.added, "the screen stays open, so the error can be read")
        assertTrue(server.invites.isEmpty())
    }

    private val able = PeerProtocol(version = 1, capabilities = setOf(PeerProtocol.GROUPS))

    /** A build that knows topics but not groups: M2's capability without M4's. */
    private val unable = PeerProtocol(version = 1, capabilities = setOf(PeerProtocol.CONVERSATIONS))

    private suspend fun loaded(viewModel: AddMembersViewModel): AddMembersUiState {
        var result: AddMembersUiState? = null
        viewModel.state.test {
            awaitItem()
            testDispatcher.scheduler.advanceUntilIdle()
            result = expectMostRecentItem()
            cancelAndIgnoreRemainingEvents()
        }
        return result!!
    }

    private companion object {
        const val GROUP = "group-1"
    }
}

/**
 * A peer directory over whatever the contact fake holds, so one list of contacts answers both
 * "who can I pick" and "what can their build receive".
 */
private class ContactsAsPeers(private val source: () -> FakeContactRepository) : PeerDirectory {
    override suspend fun remember(
        peerId: String,
        transportId: String,
        reachedAsServer: Boolean,
        displayName: String?,
    ) = Unit

    override suspend fun recordProtocol(peerId: String, protocol: PeerProtocol) = Unit
    override fun observeConversationKey(transportId: String): Flow<String> = flowOf(transportId)
    override fun observeDisplayName(transportId: String): Flow<String?> = flowOf(null)
    override suspend fun nameOf(peerId: String): String? = null

    override suspend fun contactFor(peerId: String): Contact? =
        source().observeAll().first().firstOrNull { it.contactId == peerId }

    override fun observeContact(id: String): Flow<Contact?> =
        source().observeAll().map { all -> all.firstOrNull { it.contactId == id } }
}
