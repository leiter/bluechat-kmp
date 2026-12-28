package com.bluechat.domain.interaction

import com.bluechat.domain.identity.LocalIdentity
import com.bluechat.domain.messaging.MessageSender
import com.bluechat.domain.model.ConversationKind
import com.bluechat.domain.model.PeerProtocol
import com.bluechat.domain.repository.BleController
import com.bluechat.domain.repository.BlePeripheralServer
import com.bluechat.domain.repository.ConversationDirectory
import com.bluechat.domain.repository.PeerDirectory
import kotlinx.serialization.json.JsonObject
import kotlin.time.Clock
import kotlin.uuid.Uuid

/**
 * Starts and answers a vote (M6 step 1, `doc/design-m6-votes.md`).
 *
 * The one place an interaction event is sent, as `MessageSender` is for messages, and for the
 * same reason: which route an envelope takes depends on the conversation's kind and on which
 * BLE role reaches the people in it, and three screens with three ideas about that is what
 * defects #19, #26 and #27 each were.
 *
 * Every event is **filed here first**, under the same id and clock that go on the wire, so what
 * we show ourselves is the same event the others receive and not a near-copy of it.
 */
class InteractionSender(
    private val interactions: InteractionStore,
    private val directory: ConversationDirectory,
    private val peers: PeerDirectory,
    private val client: BleController,
    private val server: BlePeripheralServer,
    private val identity: LocalIdentity,
    /** For the plain-text fallback to a build that cannot read a vote. */
    private val messages: MessageSender,
) {

    /** Asks a question. Returns the new vote's id, or null if it could not be asked. */
    suspend fun startVote(conversationId: String, question: String): String? {
        val clean = question.trim()
        if (clean.isEmpty()) return null
        val interactionId = Uuid.random().toString()
        val sent = send(conversationId, interactionId, Votes.start(clean))
        if (!sent) return null
        // Only the question falls back to text. An answer would arrive as "Bob voted Yes" in
        // the middle of the conversation, which is noise; somebody on an older build can read
        // the question and say yes or no in words, which is the whole point of the fallback.
        tellBuildsWithoutVotes(conversationId, clean)
        return interactionId
    }

    /** Answers one. Answering again replaces the earlier answer, by the rules. */
    suspend fun answer(conversationId: String, interactionId: String, choice: Choice): Boolean =
        send(conversationId, interactionId, Votes.answer(choice))

    /** Closes one. Only its starter's close counts, which the rules enforce on every device. */
    suspend fun close(conversationId: String, interactionId: String): Boolean =
        send(conversationId, interactionId, Votes.close())

    private suspend fun send(conversationId: String, interactionId: String, event: JsonObject): Boolean {
        val info = directory.find(conversationId)
        val draft = InteractionDraft(
            // A direct chat carries no conversation id on the wire, exactly as a message does:
            // the peer it is written to is the conversation.
            conversationId = conversationId.takeIf { info != null },
            interactionId = interactionId,
            kind = Votes.KIND,
            messageId = Uuid.random().toString(),
            sentAt = Clock.System.now().toEpochMilliseconds(),
            event = event,
        )

        // Filed before it is sent, and kept even if sending fails: an answer is a decision this
        // phone has made, and it reaches the others on a later connection through the host's
        // backlog. Unlike a message there is no outbox -- an event is small and idempotent, and
        // the spool already re-delivers it.
        interactions.record(
            conversationId = conversationId,
            event = InteractionEvent(
                interactionId = interactionId,
                kind = Votes.KIND,
                senderId = identity.peerId,
                messageId = draft.messageId,
                sentAt = draft.sentAt,
                event = event,
            ),
        )

        val isGroup = info?.kind == ConversationKind.Group
        return when {
            // A group we host: out to every member, and spooled for whoever is away.
            isGroup && info?.ownerId == identity.peerId -> server.sendInteractionToGroup(draft) >= 0
            // A group somebody else hosts: to the host, which relays it on.
            isGroup -> toPeer(info?.ownerId ?: return false, draft)
            // A topic, or the direct chat: to the one person it is with.
            else -> toPeer(info?.members?.firstOrNull() ?: conversationId, draft)
        }
    }

    /**
     * To one peer by whichever role reaches it -- the recorded role on its contact, as
     * `MessageSender` uses, never the live client list, which is right only while it is
     * connected (defect #19).
     */
    private suspend fun toPeer(peerId: String, draft: InteractionDraft): Boolean {
        val contact = peers.contactFor(peerId)
        return if (contact?.reachedAsServer == true) {
            server.sendInteractionTo(peerId, draft)
            true
        } else {
            client.sendInteraction(draft)
        }
    }

    /**
     * Sends the question as a plain message to anybody in the conversation whose build cannot
     * read a vote (D9).
     *
     * The event itself still goes to them: an older build ignores an envelope type it does not
     * know, so it costs nothing and keeps the relay's one-envelope-per-group shape. What they
     * would otherwise be left with is silence while everybody else answers a question they
     * never saw.
     */
    private suspend fun tellBuildsWithoutVotes(conversationId: String, question: String) {
        val info = directory.find(conversationId) ?: return
        val behind = info.members.filter {
            peers.contactFor(it)?.supports(PeerProtocol.VOTES) != true
        }
        if (behind.isEmpty()) return
        // One message in the conversation, not one each: a group's message reaches the members
        // through the host anyway, and several copies of the same question would be worse than
        // none. A build without votes still files a message naming a group it knows.
        messages.reply(conversationId, "Vote: $question")
    }
}
