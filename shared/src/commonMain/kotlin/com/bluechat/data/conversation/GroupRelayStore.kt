package com.bluechat.data.conversation

import com.bluechat.data.db.GroupRelayDao
import com.bluechat.data.db.GroupRelayEntity
import com.bluechat.data.protocol.Envelope
import com.bluechat.data.protocol.ProtocolCodec
import com.bluechat.domain.identity.LocalIdentity
import com.bluechat.domain.model.ConversationKind
import com.bluechat.domain.repository.ConversationDirectory
import kotlinx.serialization.encodeToString

/**
 * A group host's store-and-forward: what it holds for members that were away, and what it hands
 * one that asks to catch up (M4 §4.4 step 3, D3).
 *
 * Envelopes go in and come out whole, never rebuilt -- see [GroupRelayEntity] for why a rebuilt
 * copy would stop verifying.
 */
class GroupRelayStore(
    private val relay: GroupRelayDao,
    private val conversations: ConversationDirectory,
    private val identity: LocalIdentity,
) {
    /**
     * Holds one of a group's relayed envelopes -- a message, or an interaction event (M6).
     * Ignored if it is already held, so a replay adds nothing.
     */
    suspend fun keep(envelope: Envelope.Relayable) {
        val conversationId = envelope.conversationId ?: return
        relay.keep(
            GroupRelayEntity(
                conversationId = conversationId,
                senderId = envelope.senderId,
                messageUuid = envelope.messageId,
                sentAt = envelope.sentAt,
                envelope = ProtocolCodec.json.encodeToString<Envelope>(envelope),
            )
        )
    }

    /**
     * What [requester] missed in [conversationId], oldest first, or nothing at all unless it is
     * entitled to it:
     * - the conversation is known here,
     * - it is a group,
     * - **this phone hosts it** -- a member holds no backlog and answers for nobody,
     * - and the asker is in it. A group's history is not public, and this is the only check on
     *   that: the gate proved who is asking, not what they may have.
     *
     * [requester] is the link's own peer, settled by the handshake, never what an envelope
     * claimed -- `PeripheralServerCore` passes the gate's `peerId`.
     */
    suspend fun backlogFor(conversationId: String, requester: String, since: Long): List<Envelope.Relayable> {
        val info = conversations.find(conversationId) ?: return emptyList()
        if (info.kind != ConversationKind.Group) return emptyList()
        if (info.ownerId != identity.peerId) return emptyList()
        if (requester !in info.members) return emptyList()
        return relay.since(conversationId, since, requester).mapNotNull { row ->
            // A row that cannot be read is skipped rather than failing the whole catch-up: the
            // rest of the group's history is still worth having.
            runCatching { ProtocolCodec.json.decodeFromString<Envelope>(row.envelope) }
                .getOrNull() as? Envelope.Relayable
        }
    }
}
