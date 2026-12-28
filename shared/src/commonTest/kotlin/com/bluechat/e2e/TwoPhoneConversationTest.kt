package com.bluechat.e2e

import com.bluechat.domain.identity.IdentityChange
import com.bluechat.domain.identity.IdentityReplaced
import kotlinx.coroutines.flow.MutableStateFlow
import com.bluechat.domain.messaging.MessageSender
import com.bluechat.domain.model.Conversation
import com.bluechat.domain.notification.NotificationReplies

import com.bluechat.domain.messaging.IncomingMessageCoordinator
import com.bluechat.domain.model.ConversationKind
import com.bluechat.domain.model.PeerProtocol
import com.bluechat.domain.messaging.IncomingMessageCoordinator.Companion.BROADCAST_DEVICE_ID
import com.bluechat.domain.model.ConnectionState
import com.bluechat.testing.ShownNotification
import com.bluechat.data.ble.simulated.SimulatedAir
import com.bluechat.testing.SimulatedDevice
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Two complete app stacks talking over [SimulatedAir]: Alice connects as a client to Bob, who
 * runs Server Mode. Everything above the radio is production code -- coordinator,
 * repositories, ViewModels, the wire format -- so these cover what used to be checkable only
 * on two phones. What they cannot cover is listed at the top of `data/ble/simulated/SimulatedBle.kt`.
 *
 * Frames are 20 bytes (the default ATT MTU) unless a test says otherwise, so almost every
 * envelope here spans several frames.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class TwoPhoneConversationTest {

    @BeforeTest
    fun setUp() {
        Dispatchers.setMain(StandardTestDispatcher())
    }

    @AfterTest
    fun tearDown() {
        deviceScopes.forEach { it.cancel() }
        Dispatchers.resetMain()
    }

    private val deviceScopes = mutableListOf<CoroutineScope>()

    /**
     * Where a simulated phone's process-wide work runs (coordinator, inbound decoding).
     *
     * Deliberately not `backgroundScope`: `advanceUntilIdle()` stops once only background work
     * is left, so collectors there never got to subscribe and every message to the server was
     * dropped. This scope is on the same scheduler, so `advanceUntilIdle()` runs it, and it is
     * cancelled after each test.
     */
    private fun TestScope.deviceScope(): CoroutineScope =
        CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler)).also { deviceScopes += it }

    private class Phones(val air: SimulatedAir, val alice: SimulatedDevice, val bob: SimulatedDevice)

    /** Alice (client) and Bob (server, advertising). Not connected yet. */
    private fun TestScope.phones(frameSize: Int = 20): Phones {
        val air = SimulatedAir(frameSize)
        val alice = SimulatedDevice(air, "Alice", deviceScope())
        val bob = SimulatedDevice(air, "Bob", deviceScope())
        bob.server.startAdvertising()
        // Let both coordinators subscribe before anything is sent, as at app start.
        advanceUntilIdle()
        return Phones(air, alice, bob)
    }

    private suspend fun TestScope.connect(p: Phones) {
        p.alice.client.connect(p.bob.address)
        advanceUntilIdle()
    }

    // --- Delivery and identity ---------------------------------------------------------

    @Test
    fun `a client message is stored on the server under the client's identity`() = runTest {
        val p = phones()
        connect(p)

        p.alice.clientChat(p.bob.address).sendMessage("hello Bob")
        advanceUntilIdle()

        val received = p.bob.messagesIn(p.alice.peerId).single()
        assertEquals("hello Bob", received.message)
        assertEquals(false, received.isFromLocalUser)

        // Alice's own copy is keyed on Bob's peer id (learned from his profile) and was sent.
        val sent = p.alice.messagesIn(p.bob.peerId).single()
        assertEquals("Sent", sent.deliveryStatus)
        assertEquals(sent.messageUuid, received.messageUuid)
    }

    @Test
    fun `both sides learn each other's name and address from the profile exchange`() = runTest {
        val p = phones()
        connect(p)

        val bobOnAlice = assertNotNull(p.alice.contactDao.findById(p.bob.peerId))
        assertEquals("Bob", bobOnAlice.announcedName)
        assertEquals(p.bob.address, bobOnAlice.lastTransportId)

        val aliceOnBob = assertNotNull(p.bob.contactDao.findById(p.alice.peerId))
        assertEquals("Alice", aliceOnBob.announcedName)
        assertEquals(p.alice.address, aliceOnBob.lastTransportId)
    }

    @Test
    fun `both sides learn what the other's build can receive - M1`() = runTest {
        val p = phones()
        connect(p)

        // What a sender checks before using anything newer than version 1, peer offline or not.
        val bobOnAlice = assertNotNull(p.alice.peerDirectory.contactFor(p.bob.peerId))
        assertEquals(PeerProtocol.LOCAL, bobOnAlice.protocol)
        val aliceOnBob = assertNotNull(p.bob.peerDirectory.contactFor(p.alice.peerId))
        assertEquals(PeerProtocol.LOCAL, aliceOnBob.protocol)
    }

    @Test
    fun `both sides verify each other and see the same fingerprints - M3`() = runTest {
        val p = phones()
        connect(p)

        val bobOnAlice = assertNotNull(p.alice.contactRepository.observeAll().first().singleOrNull())
        val aliceOnBob = assertNotNull(p.bob.contactRepository.observeAll().first().singleOrNull())
        assertTrue(bobOnAlice.isVerified && aliceOnBob.isVerified)
        // What "Compare keys" shows: each phone's "their key" is the other's "your key".
        assertEquals(p.bob.identity.fingerprint, bobOnAlice.fingerprint)
        assertEquals(p.alice.identity.fingerprint, aliceOnBob.fingerprint)
    }

    @Test
    fun `the first message right after connecting is not lost to the handshake - M3`() = runTest {
        val p = phones()
        // Not `connect(p)`: no time for the handshake before the message is written.
        p.alice.client.connect(p.bob.address)
        p.alice.clientChat(p.bob.address).sendMessage("straight away")
        advanceUntilIdle()

        assertEquals("straight away", p.bob.messagesIn(p.alice.peerId).single().message)
        // Filed under Bob's address: the chat was opened by address, before his id was known.
        assertEquals("Sent", p.alice.chatDao.all.single().deliveryStatus)
    }

    @Test
    fun `a topic and the direct chat with the same person never mix - M2`() = runTest {
        val p = phones()
        connect(p)
        // No UI creates topics before M4, so Alice's side is set up directly.
        val topic = assertNotNull(p.alice.conversationDirectory.createTopic(p.bob.peerId, p.alice.peerId, "Holiday"))

        p.alice.clientChat(p.bob.address).sendMessage("direct hello")
        p.alice.client.send("t1", "where to?", conversationId = topic.conversationId)
        advanceUntilIdle()
        // Bob answers in the topic, through his server, as a merged chat screen will (M2 step 3).
        p.bob.server.sendTo(p.alice.peerId, "t2", "the sea", conversationId = topic.conversationId)
        advanceUntilIdle()

        // Bob learned the topic from its first message, with Alice as owner and member.
        val onBob = assertNotNull(p.bob.conversationDirectory.find(topic.conversationId))
        assertEquals(listOf(p.alice.peerId), onBob.members)

        assertEquals(listOf("direct hello"), p.bob.messagesIn(p.alice.peerId).map { it.message })
        assertEquals(listOf("where to?"), p.bob.messagesIn(topic.conversationId).map { it.message })
        assertEquals(listOf("the sea"), p.alice.messagesIn(topic.conversationId).map { it.message })
        assertEquals(p.bob.peerId, p.alice.messagesIn(topic.conversationId).single().senderId)
        // The server's group thread mirrors direct messages from its clients, not topics.
        assertEquals(
            listOf("direct hello"),
            p.bob.messagesIn(IncomingMessageCoordinator.BROADCAST_DEVICE_ID).map { it.message },
        )
    }

    @Test
    fun `no topic with a peer whose build cannot receive one - D9`() = runTest {
        val p = phones()
        connect(p)
        // Bob goes back to a build before M2: his next profile announces no `conversations`,
        // and recordProtocol replaces what was there rather than merging.
        p.alice.peerDirectory.recordProtocol(
            p.bob.peerId,
            PeerProtocol(PeerProtocol.VERSION, setOf(PeerProtocol.SEALED)),
        )

        assertNull(p.alice.conversationDirectory.createTopic(p.bob.peerId, p.alice.peerId, "Holiday"))

        // The direct chat is untouched: it is what every build understands.
        p.alice.clientChat(p.bob.address).sendMessage("direct hello")
        advanceUntilIdle()
        assertEquals(listOf("direct hello"), p.bob.messagesIn(p.alice.peerId).map { it.message })
    }

    @Test
    fun `the server mirrors client messages into its group thread - the client does not`() = runTest {
        val p = phones()
        connect(p)

        p.alice.clientChat(p.bob.address).sendMessage("to the group")
        p.bob.serverChat(p.alice.address).sendMessage("reply")
        advanceUntilIdle()

        assertEquals(listOf("to the group"), p.bob.messagesIn(BROADCAST_DEVICE_ID).map { it.message })
        // Defect #14: a client must not grow a phantom group thread.
        assertTrue(p.alice.messagesIn(BROADCAST_DEVICE_ID).isEmpty())
    }

    @Test
    fun `a group message reaches every connected client`() = runTest {
        val p = phones()
        val carol = SimulatedDevice(p.air, "Carol", deviceScope())
        connect(p)
        carol.client.connect(p.bob.address)
        advanceUntilIdle()

        p.bob.groupChat().sendMessage("hello everyone")
        advanceUntilIdle()

        assertEquals("hello everyone", p.alice.messagesIn(p.bob.peerId).single().message)
        assertEquals("hello everyone", carol.messagesIn(p.bob.peerId).single().message)
    }

    @Test
    fun `a group message with nobody connected is Failed - not Sent`() = runTest {
        val p = phones()
        p.bob.server.startAdvertising()
        advanceUntilIdle()

        p.bob.groupChat().sendMessage("is anyone there?")
        advanceUntilIdle()

        assertEquals("Failed", p.bob.messagesIn(BROADCAST_DEVICE_ID).single().deliveryStatus)
    }

    @Test
    fun `a group message that reached someone is Sent`() = runTest {
        val p = phones()
        connect(p)

        p.bob.groupChat().sendMessage("hello")
        advanceUntilIdle()

        assertEquals("Sent", p.bob.messagesIn(BROADCAST_DEVICE_ID).single { it.isFromLocalUser }.deliveryStatus)
    }

    // --- Framing: long messages, both directions -----------------------------------------

    private val longText = buildString {
        // Multi-byte characters land on frame boundaries, which is what breaks a decoder that
        // turns frames into text before reassembling them.
        repeat(40) { append("Grüße 👋 Nachricht $it. ") }
    }

    @Test
    fun `a long message from the client arrives intact`() = runTest {
        val p = phones()
        connect(p)

        p.alice.clientChat(p.bob.address).sendMessage(longText)
        advanceUntilIdle()

        assertEquals(longText, p.bob.messagesIn(p.alice.peerId).single().message)
    }

    /**
     * With the chat open, the client's inbound stream has two collectors (the coordinator and
     * the typing listener). They used to decode frames separately through one shared
     * reassembler, so a multi-frame message reached only one of them, depending on timing.
     *
     * This test covers the whole path with the chat open, but it is NOT what pins that bug:
     * here the coordinator happens to win the race even on the old code, so the test passed
     * there too. `InboundMessagesTest` checks the guarantee directly and does fail on the old
     * code.
     */
    @Test
    fun `a long message from the server arrives intact while the client's chat is open`() = runTest {
        val p = phones()
        connect(p)
        val aliceChat = p.alice.clientChat(p.bob.address)
        aliceChat.onVisibilityChanged(true)
        advanceUntilIdle()

        p.bob.serverChat(p.alice.address).sendMessage(longText)
        advanceUntilIdle()

        assertEquals(longText, p.alice.messagesIn(p.bob.peerId).single().message)
    }

    @Test
    fun `several long messages in a row all arrive in order`() = runTest {
        val p = phones()
        connect(p)
        p.alice.clientChat(p.bob.address).onVisibilityChanged(true)
        val bobChat = p.bob.serverChat(p.alice.address)

        val texts = (1..5).map { "$it: $longText" }
        texts.forEach(bobChat::sendMessage)
        advanceUntilIdle()

        assertEquals(texts, p.alice.messagesIn(p.bob.peerId).map { it.message })
    }

    // --- Read receipts (C3) ------------------------------------------------------------

    @Test
    fun `the server opening the chat marks the client's message Read`() = runTest {
        val p = phones()
        connect(p)
        p.alice.clientChat(p.bob.address).sendMessage("did you see this?")
        advanceUntilIdle()

        p.bob.serverChat(p.alice.address).onVisibilityChanged(true)
        advanceUntilIdle()

        val onAlice = p.alice.messagesIn(p.bob.peerId).single()
        assertEquals("Read", onAlice.deliveryStatus)
        assertNotNull(onAlice.readAt)
        assertNotNull(p.bob.messagesIn(p.alice.peerId).single().readAt)
    }

    @Test
    fun `the client opening the chat marks the server's message Read`() = runTest {
        val p = phones()
        connect(p)
        p.bob.serverChat(p.alice.address).sendMessage("ping")
        advanceUntilIdle()

        p.alice.clientChat(p.bob.address).onVisibilityChanged(true)
        advanceUntilIdle()

        assertEquals("Read", p.bob.messagesIn(p.alice.peerId).single().deliveryStatus)
    }

    @Test
    fun `nothing is marked Read while the chat is not on screen`() = runTest {
        val p = phones()
        connect(p)
        // The ViewModel exists (app backgrounded on this chat) but the screen is not resumed.
        p.bob.serverChat(p.alice.address)
        p.alice.clientChat(p.bob.address).sendMessage("unseen")
        advanceUntilIdle()

        assertEquals("Sent", p.alice.messagesIn(p.bob.peerId).single().deliveryStatus)
        assertNull(p.bob.messagesIn(p.alice.peerId).single().readAt)
    }

    @Test
    fun `a message arriving while the chat is open is acknowledged straight away`() = runTest {
        val p = phones()
        connect(p)
        p.bob.serverChat(p.alice.address).onVisibilityChanged(true)
        advanceUntilIdle()

        p.alice.clientChat(p.bob.address).sendMessage("live")
        advanceUntilIdle()

        assertEquals("Read", p.alice.messagesIn(p.bob.peerId).single().deliveryStatus)
    }

    // --- Notifications (E4) ------------------------------------------------------------

    @Test
    fun `a message notifies under the sender's conversation and name`() = runTest {
        val p = phones()
        connect(p)

        p.alice.clientChat(p.bob.address).sendMessage("knock knock")
        advanceUntilIdle()

        assertEquals(listOf(ShownNotification(p.alice.peerId, "Alice", "knock knock")), p.bob.notifier.shown)
    }

    @Test
    fun `no notification for the conversation on screen - and one again once it is left`() = runTest {
        val p = phones()
        connect(p)
        val aliceChat = p.alice.clientChat(p.bob.address)
        val bobChat = p.bob.serverChat(p.alice.address)

        bobChat.onVisibilityChanged(true)
        advanceUntilIdle()
        aliceChat.sendMessage("while open")
        advanceUntilIdle()
        assertTrue(p.bob.notifier.shown.isEmpty())

        bobChat.onVisibilityChanged(false)
        advanceUntilIdle()
        aliceChat.sendMessage("after leaving")
        advanceUntilIdle()
        assertEquals(listOf("after leaving"), p.bob.notifier.shown.map { it.text })
    }

    @Test
    fun `opening a conversation clears its notification`() = runTest {
        val p = phones()
        connect(p)

        p.bob.serverChat(p.alice.address).onVisibilityChanged(true)
        advanceUntilIdle()

        assertTrue(p.alice.peerId in p.bob.notifier.cancelled)
    }

    @Test
    fun `a muted conversation stores messages without notifying`() = runTest {
        val p = phones()
        connect(p)
        p.bob.conversations.setMuted(p.alice.peerId, true)

        p.alice.clientChat(p.bob.address).sendMessage("quietly")
        advanceUntilIdle()

        assertEquals("quietly", p.bob.messagesIn(p.alice.peerId).single().message)
        assertTrue(p.bob.notifier.shown.isEmpty())
    }

    @Test
    fun `a blocked sender's messages are neither stored nor notified`() = runTest {
        val p = phones()
        connect(p)
        p.bob.contactRepository.setBlocked(p.alice.peerId, true)

        p.alice.clientChat(p.bob.address).sendMessage("let me in")
        advanceUntilIdle()

        assertTrue(p.bob.messagesIn(p.alice.peerId).isEmpty())
        assertTrue(p.bob.messagesIn(BROADCAST_DEVICE_ID).isEmpty())
        assertTrue(p.bob.notifier.shown.isEmpty())
    }

    @Test
    fun `typing signals are neither stored nor notified`() = runTest {
        val p = phones()
        connect(p)

        p.alice.clientChat(p.bob.address).onTextChanged("I am typ")
        advanceUntilIdle()

        assertTrue(p.bob.chatDao.all.isEmpty())
        assertTrue(p.bob.notifier.shown.isEmpty())
    }

    // --- Connection lifecycle and the outbox ---------------------------------------------

    // --- Replying from a notification (E4) -------------------------------------------------

    @Test
    fun `the server replies from a notification - down the link the client came in on`() = runTest {
        val p = phones()
        connect(p)
        p.alice.clientChat(p.bob.address).sendMessage("lunch?")
        advanceUntilIdle()

        val outcome = NotificationReplies(p.bob.sender, p.bob.notifier).reply(p.alice.peerId, "yes, at 12")
        advanceUntilIdle()

        assertEquals(MessageSender.Outcome.Sent, outcome)
        assertEquals(listOf("lunch?", "yes, at 12"), p.bob.messagesIn(p.alice.peerId).map { it.message })
        assertEquals("Sent", p.bob.messagesIn(p.alice.peerId).last().deliveryStatus)
        assertEquals("yes, at 12", p.alice.messagesIn(p.bob.peerId).last().message)
        assertEquals(Triple(p.alice.peerId, "yes, at 12", MessageSender.Outcome.Sent), p.bob.notifier.replies.single())
    }

    @Test
    fun `the client replies from a notification - through its connection to the server`() = runTest {
        val p = phones()
        connect(p)
        p.bob.serverChat(p.alice.address).sendMessage("are you there?")
        advanceUntilIdle()

        val outcome = NotificationReplies(p.alice.sender, p.alice.notifier).reply(p.bob.peerId, "on my way")
        advanceUntilIdle()

        assertEquals(MessageSender.Outcome.Sent, outcome)
        assertEquals("on my way", p.bob.messagesIn(p.alice.peerId).last().message)
        assertEquals(p.alice.messagesIn(p.bob.peerId).last().messageUuid, p.bob.messagesIn(p.alice.peerId).last().messageUuid)
    }

    @Test
    fun `a reply after the identity was removed is neither sent nor stored`() = runTest {
        val p = phones()
        connect(p)
        p.alice.clientChat(p.bob.address).sendMessage("lunch?")
        advanceUntilIdle()
        val removed = MutableStateFlow(IdentityReplaced(IdentityChange.Removed, "Removed."))

        val outcome = NotificationReplies(p.bob.sender, p.bob.notifier, removed).reply(p.alice.peerId, "yes")
        advanceUntilIdle()

        assertEquals(MessageSender.Outcome.Failed, outcome)
        assertEquals(listOf("lunch?"), p.bob.messagesIn(p.alice.peerId).map { it.message })
    }

    @Test
    fun `a reply while the link is down is queued - and goes when the chat connects again`() = runTest {
        val p = phones()
        connect(p)
        p.bob.serverChat(p.alice.address).sendMessage("ping")
        advanceUntilIdle()
        p.alice.client.disconnect()
        advanceUntilIdle()

        assertEquals(MessageSender.Outcome.Queued, p.alice.sender.reply(p.bob.peerId, "pong"))
        advanceUntilIdle()
        assertEquals("Queued", p.alice.messagesIn(p.bob.peerId).last().deliveryStatus)

        p.alice.clientChat(p.bob.address)
        connect(p)
        assertEquals("pong", p.bob.messagesIn(p.alice.peerId).last().message)
        assertEquals("Sent", p.alice.messagesIn(p.bob.peerId).last().deliveryStatus)
    }

    @Test
    fun `a reply to a client that has left is Failed - and stays in the chat`() = runTest {
        val p = phones()
        connect(p)
        p.alice.clientChat(p.bob.address).sendMessage("bye")
        advanceUntilIdle()
        p.alice.client.disconnect()
        advanceUntilIdle()

        assertEquals(MessageSender.Outcome.Failed, p.bob.sender.reply(p.alice.peerId, "wait"))
        advanceUntilIdle()
        assertEquals("Failed", p.bob.messagesIn(p.alice.peerId).last().deliveryStatus)
    }

    @Test
    fun `a reply to the group thread goes to every client`() = runTest {
        val p = phones()
        connect(p)
        p.alice.clientChat(p.bob.address).sendMessage("hi all")
        advanceUntilIdle()

        assertEquals(MessageSender.Outcome.Sent, p.bob.sender.reply(Conversation.BROADCAST_ID, "hi everyone"))
        advanceUntilIdle()
        assertEquals("hi everyone", p.alice.messagesIn(p.bob.peerId).last().message)
    }

    @Test
    fun `nothing is stored for an unknown conversation or an empty reply`() = runTest {
        val p = phones()
        connect(p)
        assertEquals(MessageSender.Outcome.Impossible, p.bob.sender.reply("nobody", "hello?"))
        p.alice.clientChat(p.bob.address).sendMessage("hi")
        advanceUntilIdle()
        assertEquals(MessageSender.Outcome.Impossible, p.bob.sender.reply(p.alice.peerId, "   "))
        assertEquals(1, p.bob.messagesIn(p.alice.peerId).size)
    }

    @Test
    fun `a message written offline is queued and delivered on reconnect`() = runTest {
        val p = phones()
        connect(p)
        p.alice.client.disconnect()
        advanceUntilIdle()

        val aliceChat = p.alice.clientChat(p.bob.address)
        aliceChat.sendMessage("sent while away")
        advanceUntilIdle()
        assertEquals("Queued", p.alice.messagesIn(p.bob.peerId).single().deliveryStatus)
        assertEquals(1, p.alice.pendingDao.all.size)
        assertTrue(p.bob.messagesIn(p.alice.peerId).isEmpty())

        connect(p)

        assertEquals("Sent", p.alice.messagesIn(p.bob.peerId).single().deliveryStatus)
        assertTrue(p.alice.pendingDao.all.isEmpty())
        assertEquals("sent while away", p.bob.messagesIn(p.alice.peerId).single().message)
    }

    @Test
    fun `a client that disconnects leaves the server's client list`() = runTest {
        val p = phones()
        connect(p)
        assertEquals(listOf(p.alice.address), p.bob.server.connectedClients.value.map { it.identifier })

        p.alice.client.disconnect()
        advanceUntilIdle()

        assertTrue(p.bob.server.connectedClients.value.isEmpty())
    }

    /**
     * The server used to mark a message Sent even when its client had already gone: `sendTo`
     * quietly did nothing for an unknown client, so nothing went out and nothing said so.
     */
    @Test
    fun `a server message to a client that has left is marked Failed - not Sent`() = runTest {
        val p = phones()
        connect(p)
        val bobChat = p.bob.serverChat(p.alice.address)
        p.alice.client.disconnect()
        advanceUntilIdle()

        bobChat.sendMessage("anyone there?")
        advanceUntilIdle()

        assertEquals("Failed", p.bob.messagesIn(p.alice.peerId).single().deliveryStatus)
        assertTrue(p.alice.messagesIn(p.bob.peerId).isEmpty())
    }

    @Test
    fun `stopping the server disconnects its clients`() = runTest {
        val p = phones()
        connect(p)

        p.bob.server.stopAdvertising()
        advanceUntilIdle()

        assertEquals(ConnectionState.Disconnected, p.alice.client.connectionState.value)
        assertTrue(p.bob.server.connectedClients.value.isEmpty())
    }

    @Test
    fun `a conversation survives reconnecting - with no duplicate contact`() = runTest {
        val p = phones()
        connect(p)
        p.alice.clientChat(p.bob.address).sendMessage("before")
        advanceUntilIdle()
        p.alice.client.disconnect()
        advanceUntilIdle()

        connect(p)
        p.alice.clientChat(p.bob.address).sendMessage("after")
        advanceUntilIdle()

        assertEquals(listOf("before", "after"), p.bob.messagesIn(p.alice.peerId).map { it.message })
        assertEquals(1, p.bob.contactDao.all.size)
    }

    @Test
    fun `a topic's name reaches the other person - M4`() = runTest {
        // Until §4.3 the name travelled nowhere, so a topic somebody started with you was a
        // second row labelled with their name, identical to the direct chat (#43).
        val p = phones()
        connect(p)
        val topic = assertNotNull(
            p.alice.conversationDirectory.createTopic(p.bob.peerId, p.alice.peerId, "Holiday")
        )

        p.alice.client.sendConversationUpdate(topic.conversationId, "Holiday")
        advanceUntilIdle()

        val onBob = assertNotNull(p.bob.conversationDirectory.find(topic.conversationId))
        assertEquals("Holiday", onBob.title)
        assertEquals(ConversationKind.Topic, onBob.kind)
        assertEquals(p.alice.peerId, onBob.ownerId, "and it is hers, so hers to name")
    }

    @Test
    fun `a name arriving before the first message still makes the topic - M4`() = runTest {
        // A topic can be started with somebody who is not nearby, so the name may well be the
        // first thing about it they ever hear.
        val p = phones()
        connect(p)
        val topic = assertNotNull(
            p.alice.conversationDirectory.createTopic(p.bob.peerId, p.alice.peerId, "Holiday")
        )

        p.alice.client.sendConversationUpdate(topic.conversationId, "Holiday")
        advanceUntilIdle()
        p.alice.client.send("t1", "where to?", conversationId = topic.conversationId)
        advanceUntilIdle()

        val onBob = assertNotNull(p.bob.conversationDirectory.find(topic.conversationId))
        assertEquals("Holiday", onBob.title, "the message did not wipe the name")
        assertEquals(
            listOf("where to?"),
            p.bob.messagesIn(topic.conversationId).map { it.message },
        )
    }

    @Test
    fun `nobody can rename a topic of ours - M4`() = runTest {
        // An update names the sender's own conversation. Bob owns nothing here, so his claim
        // about Alice's topic changes nothing on her phone.
        val p = phones()
        connect(p)
        val topic = assertNotNull(
            p.alice.conversationDirectory.createTopic(p.bob.peerId, p.alice.peerId, "Holiday")
        )

        p.bob.server.sendConversationUpdate(p.alice.peerId, topic.conversationId, "Bob's now")
        advanceUntilIdle()

        assertEquals(
            "Holiday",
            assertNotNull(p.alice.conversationDirectory.find(topic.conversationId)).title,
        )
    }

    @Test
    fun `a topic made while they were away is named when they connect - M4`() = runTest {
        val p = phones()
        // They have met -- a topic cannot be started with somebody whose build you have never
        // heard announce `conversations` (D9) -- and then parted.
        connect(p)
        p.alice.client.disconnect()
        advanceUntilIdle()
        val topic = assertNotNull(
            p.alice.conversationDirectory.createTopic(p.bob.peerId, p.alice.peerId, "Holiday")
        )

        // Bob hears of it only when a link comes up again, which is when the profiles cross.
        connect(p)
        advanceUntilIdle()

        assertEquals(
            "Holiday",
            assertNotNull(p.bob.conversationDirectory.find(topic.conversationId)).title,
        )
    }
}
