package com.bluechat.testing

import com.bluechat.domain.group.GroupLeaving
import com.bluechat.domain.interaction.InteractionSender
import com.bluechat.domain.messaging.MessageSender

import com.bluechat.data.ble.simulated.SimulatedAir
import com.bluechat.data.ble.simulated.SimulatedCentral
import com.bluechat.data.ble.simulated.SimulatedPeripheralServer
import com.bluechat.data.identity.KeyPairIdentity
import com.bluechat.data.repository.ChatRepositoryImpl
import com.bluechat.data.repository.ContactRepositoryImpl
import com.bluechat.data.repository.MessageQueueRepositoryImpl
import com.bluechat.data.repository.PeerDirectoryImpl
import com.bluechat.domain.identity.LocalIdentity
import com.bluechat.domain.messaging.IncomingMessageCoordinator
import com.bluechat.domain.notification.ConversationVisibility
import com.bluechat.data.conversation.GroupReadTally
import com.bluechat.data.conversation.GroupRelayStore
import com.bluechat.domain.conversation.GroupAudience
import com.bluechat.domain.conversation.GroupInvites
import com.bluechat.presentation.chat.ChatViewModel
import com.bluechat.presentation.server.BroadcastChatViewModel
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope

/**
 * One phone running the app: its own storage, identity, coordinator and notifier, plus both
 * BLE roles on a shared [SimulatedAir], wired the way `SharedModule` wires the real app.
 *
 * Repositories are the production implementations over in-memory DAOs, so what a test sees in
 * [chatDao] is what the app would have written to its database.
 *
 * ViewModels run on `Dispatchers.Main`, so set it to a test dispatcher. [scope] must run on the
 * test scheduler but must not be `backgroundScope`, which `advanceUntilIdle()` does not drain;
 * see `TwoPhoneConversationTest.deviceScope`.
 */
class SimulatedDevice(
    air: SimulatedAir,
    val name: String,
    scope: CoroutineScope,
    /** This phone's Bluetooth address, shared by both roles as on a real device. */
    val address: String = "addr-$name",
    /** Its key pair (M3); a fresh one unless a test needs a particular identity. */
    val identity: LocalIdentity = KeyPairIdentity.generate(),
) {
    /** The peer id the other phones know this one by: its public key. */
    val peerId: String = identity.peerId

    val prefs = InMemoryAppPreferences(displayName = name)

    val chatDao = InMemoryChatMessageDao()
    val contactDao = InMemoryContactDao()
    val pendingDao = InMemoryPendingMessageDao()

    val chatRepository = ChatRepositoryImpl(chatDao)
    val peerDirectory = PeerDirectoryImpl(contactDao)
    val contactRepository = ContactRepositoryImpl(contactDao)
    val queueRepository = MessageQueueRepositoryImpl(pendingDao)
    val conversationDirectory = InMemoryConversationDirectory(peerDirectory, localPeerId = identity.peerId)

    /** M6 §7: the interaction log this phone files events into. */
    val interactions = InMemoryInteractionStore()
    val conversations = InMemoryConversationFlags(chatDao, contactDao, conversationDirectory)

    /** M4: a host's relay policy and its store-and-forward spool. */
    val groupRelayDao = InMemoryGroupRelayDao()
    val groupRelay = GroupRelayStore(groupRelayDao, conversationDirectory, identity)
    val groupReadDao = InMemoryGroupReadDao(groupRelayDao)
    private val groupReads = GroupReadTally(groupReadDao, groupRelayDao, conversationDirectory, identity)

    private val groupAudience = GroupAudience(conversationDirectory, identity)

    val notifier = RecordingMessageNotifier()
    val visibility = ConversationVisibility()

    val client = SimulatedCentral(air, address, prefs, identity, scope)
    // The CoroutineDispatcher key is @ExperimentalStdlibApi, and using it unmarked is due to
    // become a compile error, so the opt-in sits here rather than waiting for that.
    @OptIn(ExperimentalStdlibApi::class)
    val server = SimulatedPeripheralServer(
        air = air,
        address = address,
        prefs = prefs,
        identity = identity,
        scope = scope,
        // Tests run on one thread, so the scope's own dispatcher is a valid confinement.
        confined = requireNotNull(scope.coroutineContext[CoroutineDispatcher]),
        advertisedName = name,
        groupAudience = { conversationId, author -> groupAudience(conversationId, author) },
        spoolGroupMessage = { groupRelay.keep(it) },
        groupBacklog = { conversationId, requester, since -> groupRelay.backlogFor(conversationId, requester, since) },
    )

    /** Sending, as the app's single: the chat screens and notification replies share it. */
    val sender by lazy { MessageSender(chatRepository, queueRepository, client, server, conversations, conversationDirectory, peerDirectory) }

    /** M6: leaving a group. */
    val leaving by lazy {
        GroupLeaving(
            directory = conversationDirectory,
            peers = peerDirectory,
            client = client,
            identity = identity,
        )
    }

    /** M6 §7: the one place this phone sends an interaction event. */
    val votes by lazy {
        InteractionSender(
            interactions = interactions,
            directory = conversationDirectory,
            peers = peerDirectory,
            client = client,
            server = server,
            identity = identity,
            messages = sender,
        )
    }

    init {
        IncomingMessageCoordinator(
            server = server,
            bleController = client,
            chatRepository = chatRepository,
            peerDirectory = peerDirectory,
            messageNotifier = notifier,
            conversationRepository = conversations,
            conversationVisibility = visibility,
            conversationDirectory = conversationDirectory,
        groupReads = groupReads,
        groupInvites = GroupInvites(server, conversationDirectory),
            interactions = interactions,
        identity = identity,
            scope = scope,
        ).start()
    }

    /** The client-role chat screen for the server at [serverAddress]. */
    fun clientChat(serverAddress: String) = ChatViewModel(
        transportId = serverAddress,
        bleController = client,
        chatRepository = chatRepository,
        peerDirectory = peerDirectory,
        server = server,
        messageQueueRepository = queueRepository,
        conversationVisibility = visibility,
        sender = sender,
    )

    /**
     * The chat screen for a client at [clientAddress]: the same screen as [clientChat] since
     * M4's route unification, opened on a peer that dialled us rather than one we dialled.
     */
    fun serverChat(clientAddress: String) = clientChat(clientAddress)

    fun groupChat() = BroadcastChatViewModel(server = server, chatRepository = chatRepository, sender = sender)

    /** Everything stored for one conversation, oldest first. */
    fun messagesIn(conversationId: String) =
        chatDao.all.filter { it.conversationId == conversationId }.sortedBy { it.timestamp }
}
