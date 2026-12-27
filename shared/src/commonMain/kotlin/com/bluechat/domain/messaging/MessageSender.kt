package com.bluechat.domain.messaging

import com.bluechat.data.ble.bleLog
import com.bluechat.domain.model.ChatMessage
import com.bluechat.domain.model.ConnectionState
import com.bluechat.domain.model.Conversation
import com.bluechat.domain.model.ConversationKind
import com.bluechat.domain.model.DeliveryStatus
import com.bluechat.domain.model.PeerProtocol
import com.bluechat.domain.repository.BleController
import com.bluechat.domain.repository.BlePeripheralServer
import com.bluechat.domain.repository.ChatRepository
import com.bluechat.domain.repository.ConversationDirectory
import com.bluechat.domain.repository.ConversationRepository
import com.bluechat.domain.repository.MessageQueueRepository
import com.bluechat.domain.repository.PeerDirectory
import kotlinx.coroutines.flow.first
import kotlin.time.Clock
import kotlin.uuid.Uuid

/**
 * Sending a message, in one place: the chat screens and a reply from a notification (E4) go
 * through here. Each send stores the message first, under the id that goes on the wire (so
 * the peer's read receipt finds the row), then sends and records how it went.
 *
 * Which role reaches a peer is the caller's to know on a chat screen (it is the screen's). A
 * notification reply has no screen, so [reply] works it out as the chat list does.
 */
class MessageSender(
    private val chatRepository: ChatRepository,
    private val queue: MessageQueueRepository,
    private val client: BleController,
    private val server: BlePeripheralServer,
    private val conversations: ConversationRepository,
    private val directory: ConversationDirectory,
    private val peers: PeerDirectory,
) {
    enum class Outcome {
        Sent,

        /** In the outbox: it goes when the chat with this peer is next connected. */
        Queued,

        /** Stored and marked Failed; the chat shows it. */
        Failed,

        /**
         * Nothing was stored: no such conversation, a blocked one, an empty text, or a topic
         * message for a peer whose build cannot receive one (D9).
         */
        Impossible,
    }

    /**
     * Through our client connection. Not connected -- or, with [peerAddress], connected to
     * someone else -- the message goes into the outbox.
     */
    suspend fun sendAsClient(
        conversationId: String,
        text: String,
        topicId: String? = null,
        peerAddress: String? = null,
    ): Outcome {
        if (topicId != null && !carriesTopics(topicId)) return Outcome.Impossible
        val connected = client.connectionState.value == ConnectionState.Connected &&
            (peerAddress == null || client.connectedDeviceId.value == peerAddress)
        val messageId = Uuid.random().toString()
        val id = store(conversationId, text, messageId, if (connected) DeliveryStatus.Sending else DeliveryStatus.Queued)
        if (!connected) {
            queue.queueMessage(conversationId, "$id:$messageId:$text")
            return Outcome.Queued
        }
        return record(id) { client.send(messageId, text, topicId) }
    }

    /** Sends what [conversationId]'s outbox holds. Entries are `"chatMessageId:messageUuid:text"`. */
    suspend fun drainOutbox(conversationId: String, topicId: String? = null) {
        // A topic queued while the peer could receive one, drained after it downgraded: the
        // entries stay in the outbox rather than landing in that peer's direct chat (D9).
        if (topicId != null && !carriesTopics(topicId)) return
        for (pending in queue.getMessagesToSend(conversationId)) {
            val parts = pending.message.split(":", limit = 3)
            val chatMessageId = parts.getOrNull(0)?.toLongOrNull()
            val messageId = parts.getOrNull(1)?.takeIf { it.isNotBlank() } ?: Uuid.random().toString()
            val body = parts.getOrNull(2) ?: pending.message
            try {
                chatMessageId?.let { chatRepository.updateMessageStatus(it, DeliveryStatus.Sending) }
                client.send(messageId, body, topicId)
                chatMessageId?.let { chatRepository.updateMessageStatus(it, DeliveryStatus.Sent) }
                queue.removeMessage(pending.id)
            } catch (e: Exception) {
                // Say why, for the same reason `record` does: a bare catch here hid why a
                // reply queued from a notification would not drain over a healthy, sealed
                // link (2026-12-26). The chat only shows "Failed".
                bleLog("Send", "queued message $chatMessageId failed: ${e::class.simpleName}: ${e.message}")
                queue.incrementRetryCount(pending.id)
                chatMessageId?.let { chatRepository.updateMessageStatus(it, DeliveryStatus.Failed) }
            }
        }
    }

    /**
     * Through our server, to the peer [peerId]. There is no outbox on this side.
     *
     * The peer is named by identity; the server resolves which link that is at the moment of
     * sending. Handing it an address instead let a message go to whoever happened to be on
     * the other end of it (#26, #27).
     */
    suspend fun sendAsServer(conversationId: String, peerId: String, text: String, topicId: String? = null): Outcome {
        if (topicId != null && !carriesTopics(topicId)) return Outcome.Impossible
        val messageId = Uuid.random().toString()
        val id = store(conversationId, text, messageId, DeliveryStatus.Sending)
        return record(id) { server.sendTo(peerId, messageId, text, topicId) }
    }

    /** To every client of our server, in the group thread. */
    suspend fun broadcast(conversationId: String, text: String): Outcome {
        val messageId = Uuid.random().toString()
        val id = store(conversationId, text, messageId, DeliveryStatus.Sending)
        // Nobody connected, or nobody got all of it: that is not "Sent".
        return record(id) { check(server.sendToAll(messageId, text) > 0) { "nobody received it" } }
    }

    /**
     * To every member of a group **this phone hosts** (M4 §4.4), kept for those that are away.
     *
     * Not [broadcast]: that goes to whoever is connected and carries no conversation id, so it
     * lands in every client's old group thread. This is addressed to a membership, and a member
     * that is away is not a failure -- it is what the host's backlog exists for. So the message
     * counts as sent once it is held, even if nobody is connected at all.
     */
    suspend fun sendToGroup(conversationId: String, text: String): Outcome {
        if (text.isBlank()) return Outcome.Impossible
        // Only a group of ours fans out. Asked here rather than inferred from the screen the
        // send came from: for a group we do not host there is no audience and nothing is
        // spooled, so the message would be stored and marked Sent having gone nowhere.
        if (directory.groupsWeHost().none { it.conversationId == conversationId }) {
            return Outcome.Impossible
        }
        val messageId = Uuid.random().toString()
        val id = store(conversationId, text, messageId, DeliveryStatus.Sending)
        return record(id) { server.sendToGroup(conversationId, messageId, text) }
    }

    /**
     * A reply typed into [conversationId]'s notification. Goes the way a tap on that row of the
     * chat list would open it: the role the peer was last reached in, recorded on its contact
     * (defect #19), or the live client list for a peer never reached yet.
     */
    suspend fun reply(conversationId: String, text: String): Outcome {
        if (text.isBlank()) return Outcome.Impossible
        val conversation = conversations.observeAll().first().firstOrNull { it.conversationId == conversationId }
            ?: return Outcome.Impossible
        if (conversation.isBlocked) return Outcome.Impossible
        if (conversation.isGroup) return replyToGroup(conversation, text)
        val address = conversation.peerTransportId ?: return Outcome.Impossible
        val topicId = conversationId.takeIf { conversation.kind == ConversationKind.Topic }
        val peerId = conversation.peerId
        val serverSide = conversation.peerReachedAsServer
            // Identity, not address: the client list is keyed on who each client is, and the
            // address on a conversation row can be one its peer has already left.
            ?: (peerId != null && server.connectedClients.value.any { it.peerId == peerId })
        return sendToPeer(conversationId, peerId, text, topicId, address, reachedAsServer = serverSide)
    }

    /**
     * Send to a named peer in whichever role reaches it: the one place that choice is made.
     *
     * [reply] has a conversation row to read the role from. A chat screen may not: opened
     * straight from the device picker or the server's client list, it is talking to someone
     * no row exists for yet, and the first message still has to go. It passes what it does
     * know, and the role falls back to the live client list, by identity.
     *
     * Keeping both callers on one rule is the point. The role used to be worked out in each
     * screen, and each worked it out differently -- which is how a chat could reply over
     * another peer's link (#26) and how the server's chat lost a client that moved (#27).
     */
    suspend fun sendToPeer(
        conversationId: String,
        peerId: String?,
        text: String,
        topicId: String?,
        peerAddress: String,
        reachedAsServer: Boolean? = null,
    ): Outcome {
        if (text.isBlank()) return Outcome.Impossible
        val serverSide = reachedAsServer
            // Identity, not address: the client list is keyed on who each client is, and the
            // address on a conversation row can be one its peer has already left.
            ?: (peerId != null && server.connectedClients.value.any { it.peerId == peerId })
        return when {
            !serverSide -> sendAsClient(conversationId, text, topicId, peerAddress = peerAddress)
            // A client of ours is addressed by identity, so one we cannot name we cannot
            // reply to. In practice a conversation only exists once its peer has announced
            // itself, so this is the unreachable arm of the three.
            peerId == null -> Outcome.Impossible
            else -> sendAsServer(conversationId, peerId, text, topicId)
        }
    }

    /**
     * A reply typed into a group's notification (M4).
     *
     * Reads the same two facts `Routes.forConversation` does, and must keep agreeing with it:
     * a host has no address of its own and fans out, a member reaches the group through the
     * host, and only the pre-M4 `broadcast` thread -- which has no host -- goes to everyone
     * connected. Sending every group that way, as this did, put the reply in the legacy thread
     * of whoever happened to be connected, named no conversation, and never reached a member
     * who was away.
     */
    private suspend fun replyToGroup(conversation: Conversation, text: String): Outcome = when {
        conversation.hostId == null -> broadcast(conversation.conversationId, text)
        conversation.peerTransportId == null -> sendToGroup(conversation.conversationId, text)
        else -> sendToPeer(
            conversationId = conversation.conversationId,
            peerId = conversation.peerId ?: conversation.hostId,
            text = text,
            topicId = conversation.conversationId,
            peerAddress = conversation.peerTransportId,
            reachedAsServer = conversation.peerReachedAsServer,
        )
    }

    /**
     * Whether [topicId]'s peer can receive a topic message (D9).
     *
     * [ConversationDirectory.createTopic] already refuses a topic with a peer that cannot, so
     * this catches the one case that slips past it: a peer that *went back* to a build before
     * M2, which `recordProtocol` duly strips of its capabilities. Without this the message
     * would land in that peer's direct chat without a word. A topic this device has no record
     * of is refused too -- there is then nobody to check.
     */
    private suspend fun carriesTopics(topicId: String): Boolean {
        val info = directory.find(topicId) ?: return false
        if (info.kind == ConversationKind.Group) {
            // M4: a group message is handed to the host, which has to be able to relay it, so
            // the host's `groups` is what matters -- not some member's `conversations`. Reaching
            // here at all means we are a member: a host's own sends go through [sendToGroup].
            val host = info.ownerId ?: return false
            return peers.contactFor(host)?.supports(PeerProtocol.GROUPS) == true
        }
        // The topic's other member, not whatever address we are connected to: the answer is the
        // same in both roles, and it does not depend on a live link.
        val member = info.members.firstOrNull() ?: return false
        return peers.contactFor(member)?.supports(PeerProtocol.CONVERSATIONS) == true
    }

    private suspend fun store(conversationId: String, text: String, messageId: String, status: DeliveryStatus): Long =
        chatRepository.insertMessage(
            ChatMessage(
                conversationId = conversationId,
                message = text,
                isFromLocalUser = true,
                timestamp = Clock.System.now().toEpochMilliseconds(),
                deliveryStatus = status,
                messageUuid = messageId,
            ),
        )

    private suspend fun record(id: Long, send: suspend () -> Unit): Outcome = try {
        send()
        chatRepository.updateMessageStatus(id, DeliveryStatus.Sent)
        Outcome.Sent
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Exception) {
        // Say why. A bare `catch (_: Exception)` here cost a device session: every send past
        // ~125 characters was marked Failed with nothing in logcat to say what threw
        // (2026-12-26, the frame-size cap). The chat still only shows "Failed".
        bleLog("Send", "message $id failed: ${e::class.simpleName}: ${e.message}")
        chatRepository.updateMessageStatus(id, DeliveryStatus.Failed)
        Outcome.Failed
    }
}
