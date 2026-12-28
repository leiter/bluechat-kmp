package com.bluechat.domain.messaging

import kotlin.test.assertNull
import com.bluechat.domain.model.ConversationKind
import com.bluechat.data.conversation.GroupReadTally
import com.bluechat.domain.conversation.GroupInvites
import com.bluechat.data.identity.KeyPairIdentity
import com.bluechat.testing.InMemoryGroupReadDao
import com.bluechat.testing.InMemoryGroupRelayDao
import com.bluechat.testing.InMemoryConversationDirectory
import com.bluechat.testing.InMemoryInteractionStore
import com.bluechat.domain.model.Contact
import com.bluechat.domain.model.Conversation
import com.bluechat.domain.model.PeerMessage
import com.bluechat.domain.model.PeerProtocol
import com.bluechat.domain.notification.ConversationVisibility
import com.bluechat.domain.notification.MessageNotifier
import com.bluechat.domain.model.ChatMessage
import com.bluechat.domain.repository.ChatRepository
import com.bluechat.domain.repository.PeerDirectory
import com.bluechat.presentation.chat.FakeBleController
import com.bluechat.presentation.chat.FakeChatRepository
import com.bluechat.presentation.conversations.FakeConversationRepository
import com.bluechat.presentation.conversations.FakePeripheralServer
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** E4: which inbound messages notify, and under which conversation. */
@OptIn(ExperimentalCoroutinesApi::class)
class IncomingMessageCoordinatorTest {

    private val server = FakePeripheralServer()
    private val client = FakeBleController()
    private val chatRepository = FakeChatRepository()
    private val conversations = FakeConversationRepository()
    private val peers = FakePeerDirectory()
    private val notifier = RecordingNotifier()
    private val visibility = ConversationVisibility()
    private val identity = KeyPairIdentity.generate()
    private val directory = InMemoryConversationDirectory(localPeerId = identity.peerId)
    private val groupReadDao = InMemoryGroupReadDao()
    private val groupRelayDao = InMemoryGroupRelayDao()
    private val groupReads = GroupReadTally(groupReadDao, groupRelayDao, directory, identity)
    private val groupInvites = GroupInvites(server, directory)
    private val interactions = InMemoryInteractionStore()

    private fun TestScope.startCoordinator() =
        IncomingMessageCoordinator(
            server = server,
            bleController = client,
            chatRepository = chatRepository,
            peerDirectory = peers,
            messageNotifier = notifier,
            conversationRepository = conversations,
            conversationVisibility = visibility,
            conversationDirectory = directory,
            groupReads = groupReads,
            groupInvites = groupInvites,
            interactions = interactions,
            identity = identity,
            scope = backgroundScope,
        ).start()

    private fun text(peerId: String, body: String = "hi") = PeerMessage.Text(
        transportId = "AA:BB:$peerId",
        peerId = peerId,
        messageId = "msg-$body",
        sentAt = 0L,
        body = body,
    )

    @Test
    fun `a message notifies under its conversation with the sender's name`() =
        runTest(UnconfinedTestDispatcher()) {
            peers.contacts["alice"] = contact("alice", name = "Alice")
            startCoordinator()

            client.emitIncomingMessage(text("alice", "hello"))

            assertEquals(listOf(Shown("alice", "Alice", "hello")), notifier.shown)
            assertEquals(listOf("alice"), chatRepository.insertedMessages.map { it.conversationId })
        }

    // --- M2: conversations with ids of their own -------------------------------------------

    private val TOPIC = "5f0c7c2e-9a51-4c3e-8a7e-2b1d6f4e9c10"
    private val GROUP = "group-1"

    private fun inTopic(peerId: String, topicId: String, body: String) =
        text(peerId, body).copy(conversationId = topicId)

    @Test
    fun `a message for a new topic opens it - with the sender as owner and member`() =
        runTest(UnconfinedTestDispatcher()) {
            peers.contacts["alice"] = contact("alice", name = "Alice")
            startCoordinator()

            client.emitIncomingMessage(inTopic("alice", TOPIC, "holiday?"))

            val stored = chatRepository.insertedMessages.single()
            assertEquals(TOPIC, stored.conversationId)
            assertEquals("alice", stored.senderId)
            val topic = assertNotNull(directory.find(TOPIC))
            assertEquals(ConversationKind.Topic, topic.kind)
            assertEquals(listOf("alice"), topic.members)
            assertEquals("alice", topic.ownerId)
            // Notified under the topic, so tapping it opens the topic, not the direct chat.
            assertEquals(listOf(Shown(TOPIC, "Alice", "holiday?")), notifier.shown)
        }

    @Test
    fun `direct and topic messages from one person stay apart`() =
        runTest(UnconfinedTestDispatcher()) {
            startCoordinator()

            client.emitIncomingMessage(text("alice", "direct"))
            client.emitIncomingMessage(inTopic("alice", TOPIC, "in the topic"))
            client.emitIncomingMessage(text("alice", "direct again"))

            assertEquals(
                mapOf("alice" to listOf("direct", "direct again"), TOPIC to listOf("in the topic")),
                chatRepository.insertedMessages.groupBy({ it.conversationId }, { it.message }),
            )
        }

    @Test
    fun `a topic message to the server is not mirrored into its group thread`() =
        runTest(UnconfinedTestDispatcher()) {
            startCoordinator()

            server.emitIncomingMessage(inTopic("alice", TOPIC, "just us"))

            assertEquals(listOf(TOPIC), chatRepository.insertedMessages.map { it.conversationId })
        }

    @Test
    fun `someone who is not in a topic cannot write into it`() =
        runTest(UnconfinedTestDispatcher()) {
            directory.rememberTopic(TOPIC, "alice")
            startCoordinator()

            client.emitIncomingMessage(inTopic("mallory", TOPIC, "let me in"))

            assertEquals(emptyList(), chatRepository.insertedMessages)
            assertEquals(emptyList(), notifier.shown)
        }

    @Test
    fun `a peer cannot write into our direct chat with someone else by naming them`() =
        runTest(UnconfinedTestDispatcher()) {
            // Carol's peer id is a UUID too, so only knowing her as a contact gives it away.
            val carol = "0b9d2a4e-1f6c-4d8a-9e3b-7c5a2f1d8e60"
            peers.contacts[carol] = contact(carol, name = "Carol")
            startCoordinator()

            client.emitIncomingMessage(inTopic("mallory", carol, "it's me, Carol"))

            assertEquals(emptyList(), chatRepository.insertedMessages)
            assertNull(directory.find(carol))
        }

    @Test
    fun `a new conversation id that is not a UUID is refused`() =
        runTest(UnconfinedTestDispatcher()) {
            startCoordinator()

            client.emitIncomingMessage(inTopic("alice", "settings?x=1", "odd"))

            assertEquals(emptyList(), chatRepository.insertedMessages)
        }

    @Test
    fun `a message naming the old broadcast thread is dropped - it has no members`() =
        runTest(UnconfinedTestDispatcher()) {
            // Real groups do arrive now (M4), but the pre-M4 broadcast thread has no member
            // list, so nobody can be shown to belong to it and nothing may be filed there.
            startCoordinator()

            server.emitIncomingMessage(inTopic("alice", Conversation.BROADCAST_ID, "to everyone"))

            assertEquals(emptyList(), chatRepository.insertedMessages)
        }

    @Test
    fun `a profile records what the peer's build can receive`() =
        runTest(UnconfinedTestDispatcher()) {
            startCoordinator()
            val announced = PeerProtocol(version = 1, capabilities = setOf("conversations"))

            client.emitIncomingMessage(
                PeerMessage.Profile(transportId = "AA:BB", peerId = "alice", displayName = "Alice", protocol = announced),
            )

            assertEquals(mapOf("alice" to announced), peers.recordedProtocols)
        }

    @Test
    fun `a message through our server records the peer as reached in the server role`() =
        runTest(UnconfinedTestDispatcher()) {
            startCoordinator()

            server.emitIncomingMessage(text("alice", "hello"))

            // What the chat list later routes on: alice dialled us, so only the peripheral
            // role can reply to her, connected right now or not (#19).
            assertEquals(mapOf("alice" to true), peers.rememberedRoles)
        }

    @Test
    fun `a message we received as central records the peer as reached in the client role`() =
        runTest(UnconfinedTestDispatcher()) {
            startCoordinator()

            client.emitIncomingMessage(text("bob", "hello"))

            assertEquals(mapOf("bob" to false), peers.rememberedRoles)
        }

    @Test
    fun `the role recorded for a peer follows the transport it was last reached on`() =
        runTest(UnconfinedTestDispatcher()) {
            // A device can hold both roles at once, and a peer can swap sides between
            // sessions. The newest connection is the one that can carry a reply, so it wins.
            startCoordinator()

            server.emitIncomingMessage(text("alice", "as a client of ours"))
            client.emitIncomingMessage(text("alice", "now we dialled her"))

            assertEquals(mapOf("alice" to false), peers.rememberedRoles)
        }

    @Test
    fun `messages in one conversation share its notification`() =
        runTest(UnconfinedTestDispatcher()) {
            startCoordinator()

            client.emitIncomingMessage(text("alice", "one"))
            client.emitIncomingMessage(text("alice", "two"))
            client.emitIncomingMessage(text("bob", "three"))

            assertEquals(listOf("alice", "alice", "bob"), notifier.shown.map { it.conversationId })
        }

    @Test
    fun `a muted conversation stores the message but does not notify`() =
        runTest(UnconfinedTestDispatcher()) {
            conversations.set(conversation("alice", muted = true))
            startCoordinator()

            client.emitIncomingMessage(text("alice"))

            assertTrue(notifier.shown.isEmpty())
            assertEquals(1, chatRepository.insertedMessages.size)
        }

    @Test
    fun `the conversation on screen does not notify - others still do`() =
        runTest(UnconfinedTestDispatcher()) {
            startCoordinator()
            visibility.show("alice")

            client.emitIncomingMessage(text("alice"))
            client.emitIncomingMessage(text("bob"))

            assertEquals(listOf("bob"), notifier.shown.map { it.conversationId })
        }

    @Test
    fun `a blocked sender is neither stored nor notified`() =
        runTest(UnconfinedTestDispatcher()) {
            peers.contacts["mallory"] = contact("mallory", blocked = true)
            startCoordinator()

            client.emitIncomingMessage(text("mallory"))

            assertTrue(notifier.shown.isEmpty())
            assertTrue(chatRepository.insertedMessages.isEmpty())
        }

    @Test
    fun `a server-side message is mirrored to the group thread but notifies once`() =
        runTest(UnconfinedTestDispatcher()) {
            startCoordinator()

            server.emitIncomingMessage(text("alice"))

            assertEquals(
                listOf("alice", IncomingMessageCoordinator.BROADCAST_DEVICE_ID),
                chatRepository.insertedMessages.map { it.conversationId },
            )
            assertEquals(listOf("alice"), notifier.shown.map { it.conversationId })
        }

    @Test
    fun `opening a conversation clears its notification`() =
        runTest(UnconfinedTestDispatcher()) {
            startCoordinator()

            visibility.show("alice")

            assertEquals(listOf("alice"), notifier.cancelled)
        }

    /**
     * One failure while handling a message must not end message intake for the rest of the
     * process. The collector used to end in `.catch {}`, which completes the flow: after the
     * first exception nothing was stored or notified again until the app restarted.
     */
    @Test
    fun `a message that fails to store does not stop later messages - and the error is reported`() =
        runTest(UnconfinedTestDispatcher()) {
            val failingOnce = FailingOnceChatRepository(chatRepository)
            IncomingMessageCoordinator(
                server = server,
                bleController = client,
                chatRepository = failingOnce,
                peerDirectory = peers,
                messageNotifier = notifier,
                conversationRepository = conversations,
                conversationVisibility = visibility,
                conversationDirectory = directory,
                groupReads = groupReads,
                groupInvites = groupInvites,
            interactions = interactions,
                identity = identity,
                scope = backgroundScope,
            ).also { coordinator ->
                coordinator.start()

                client.emitIncomingMessage(text("alice", "lost"))
                assertNotNull(coordinator.lastError.value)

                client.emitIncomingMessage(text("alice", "kept"))
                server.emitIncomingMessage(text("bob", "also kept"))
            }

            assertEquals(
                listOf("kept", "also kept"),
                chatRepository.insertedMessages.filter { it.conversationId != IncomingMessageCoordinator.BROADCAST_DEVICE_ID }.map { it.message },
            )
        }

    private fun contact(id: String, name: String? = null, blocked: Boolean = false) = Contact(
        contactId = id,
        announcedName = name,
        nickname = null,
        lastTransportId = "AA:BB:$id",
        firstSeenAt = 0L,
        lastSeenAt = 0L,
        isBlocked = blocked,
    )

    private fun conversation(id: String, muted: Boolean) = Conversation(
        conversationId = id,
        title = id,
        lastMessageAt = 0L,
        preview = null,
        previewIsFromLocalUser = false,
        unreadCount = 0,
        isGroup = false,
        isKnownContact = true,
        peerTransportId = null,
        peerReachedAsServer = null,
        isBlocked = false,
        isPinned = false,
        isMuted = muted,
        isArchived = false,
    )

    // ---- M4 §4.4 step 3: a member catches up on a group when the host's link comes up (D3) ----

    private fun inGroup(peerId: String, body: String, sentAt: Long) = PeerMessage.Text(
        transportId = "AA:BB:$peerId",
        peerId = peerId,
        messageId = "msg-$body",
        sentAt = sentAt,
        body = body,
        conversationId = GROUP,
    )

    @Test
    fun `a group message from a member is filed under the group - M4`() =
        runTest(UnconfinedTestDispatcher()) {
            // Before M4 every group message was dropped here: only topics were let through.
            directory.seedGroup(GROUP, hostId = "host", members = listOf("host", "alice"))
            startCoordinator()

            client.emitIncomingMessage(inGroup("alice", "hello group", sentAt = 10))

            assertEquals(listOf(GROUP), chatRepository.insertedMessages.map { it.conversationId })
        }

    @Test
    fun `a group message from somebody who is not a member is dropped`() =
        runTest(UnconfinedTestDispatcher()) {
            // The gate proved who wrote it; whether they belong here is this layer's decision.
            directory.seedGroup(GROUP, hostId = "host", members = listOf("host", "alice"))
            startCoordinator()

            client.emitIncomingMessage(inGroup("mallory", "let me in", sentAt = 10))

            assertEquals(emptyList(), chatRepository.insertedMessages.map { it.conversationId })
        }

    @Test
    fun `holding a group message moves the catch-up watermark to the author's clock`() =
        runTest(UnconfinedTestDispatcher()) {
            directory.seedGroup(GROUP, hostId = "host", members = listOf("host", "alice"))
            startCoordinator()

            client.emitIncomingMessage(inGroup("alice", "first", sentAt = 10))
            client.emitIncomingMessage(inGroup("alice", "second", sentAt = 30))
            // Out of order: the watermark must not go back, or the host would repeat itself.
            client.emitIncomingMessage(inGroup("alice", "late", sentAt = 20))

            assertEquals(30L, directory.caughtUpTo[GROUP])
        }

    @Test
    fun `a host's link coming up asks for what we missed in its groups`() =
        runTest(UnconfinedTestDispatcher()) {
            directory.seedGroup(GROUP, hostId = "host", members = listOf("host", "alice"))
            startCoordinator()
            client.emitIncomingMessage(inGroup("alice", "earlier", sentAt = 10))
            client.groupSyncs.clear()

            client.emitIncomingMessage(PeerMessage.Profile("AA:BB:host", "host", "Host"))

            assertEquals(listOf(GROUP to 10L), client.groupSyncs, "from where we left off")
        }

    @Test
    fun `nothing is asked of a peer that hosts none of our groups`() =
        runTest(UnconfinedTestDispatcher()) {
            directory.seedGroup(GROUP, hostId = "host", members = listOf("host", "alice"))
            startCoordinator()

            client.emitIncomingMessage(PeerMessage.Profile("AA:BB:alice", "alice", "Alice"))

            assertEquals(emptyList(), client.groupSyncs)
        }

    @Test
    fun `a group of our own is not something to catch up on`() =
        runTest(UnconfinedTestDispatcher()) {
            // We host it, so we are where the backlog is. Asking a member would be backwards.
            directory.seedGroup(GROUP, hostId = "local", members = listOf("alice", "bob"))
            startCoordinator()

            client.emitIncomingMessage(PeerMessage.Profile("AA:BB:alice", "alice", "Alice"))

            assertEquals(emptyList(), client.groupSyncs)
        }
}

private data class Shown(val conversationId: String, val senderName: String, val text: String)

private class RecordingNotifier : MessageNotifier {
    val shown = mutableListOf<Shown>()
    val cancelled = mutableListOf<String>()

    override fun showMessage(conversationId: String, senderName: String, text: String, timestamp: Long) {
        shown += Shown(conversationId, senderName, text)
    }

    override fun cancel(conversationId: String) {
        cancelled += conversationId
    }

    override fun showReply(conversationId: String, text: String, outcome: MessageSender.Outcome) {}
}

private class FakePeerDirectory : PeerDirectory {
    val contacts = mutableMapOf<String, Contact>()

    /** Peer id to the role it was last remembered in, as the contacts table would record it. */
    val rememberedRoles = mutableMapOf<String, Boolean>()

    override suspend fun remember(
        peerId: String,
        transportId: String,
        reachedAsServer: Boolean,
        displayName: String?,
    ) {
        rememberedRoles[peerId] = reachedAsServer
    }
    /** Peer id to the protocol its last profile announced. */
    val recordedProtocols = mutableMapOf<String, PeerProtocol>()
    override suspend fun recordProtocol(peerId: String, protocol: PeerProtocol) {
        recordedProtocols[peerId] = protocol
    }
    override fun observeConversationKey(transportId: String): Flow<String> = flowOf(transportId)
    override fun observeDisplayName(transportId: String): Flow<String?> = flowOf(null)
    override suspend fun nameOf(peerId: String): String? = contacts[peerId]?.displayName
    override suspend fun contactFor(peerId: String): Contact? = contacts[peerId]

    override fun observeContact(id: String): Flow<Contact?> = flowOf(contacts[id])
}

/** Throws on the first insert, as a full disk or a closed database would, then behaves. */
private class FailingOnceChatRepository(
    private val delegate: ChatRepository,
) : ChatRepository by delegate {
    private var failed = false

    override suspend fun insertMessage(message: ChatMessage): Long {
        failOnce()
        return delegate.insertMessage(message)
    }

    override suspend fun insertIncomingMessage(message: ChatMessage): Boolean {
        failOnce()
        return delegate.insertIncomingMessage(message)
    }

    private fun failOnce() {
        if (!failed) {
            failed = true
            throw IllegalStateException("database is closed")
        }
    }
}
