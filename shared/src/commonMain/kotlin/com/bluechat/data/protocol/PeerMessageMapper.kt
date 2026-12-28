package com.bluechat.data.protocol

import com.bluechat.domain.model.PeerMessage
import com.bluechat.domain.model.PeerProtocol

/**
 * Maps a decoded wire [Envelope] onto the domain type, keeping the wire format in this layer.
 * `null` for a [Envelope.Hello], which belongs to the link's handshake and means nothing above it.
 */
internal fun Envelope.toPeerMessage(transportId: String): PeerMessage? = when (this) {
    is Envelope.Hello -> null

    // The gate opens a sealed envelope and passes on what was inside; one never gets this far.
    is Envelope.Sealed -> null

    // Answered by the server core, which holds the group's backlog; the app never sees one.
    is Envelope.Sync -> null
    is Envelope.Interaction -> PeerMessage.Interaction(
        transportId = transportId,
        // The author, not the peer this arrived from: for a relayed event the gate proved only
        // who passed it on, and `authorSignature` is what settles who wrote it (checked before
        // this, where the relay is admitted).
        peerId = senderId,
        conversationId = conversationId,
        interactionId = interactionId,
        kind = kind,
        messageId = messageId,
        sentAt = sentAt,
        event = event,
    )

    is Envelope.ConversationUpdate -> PeerMessage.ConversationUpdate(
        transportId = transportId,
        peerId = senderId,
        conversationId = conversationId,
        title = title,
    )

    is Envelope.GroupInvite -> PeerMessage.GroupInvite(
        transportId = transportId,
        peerId = senderId,
        conversationId = conversationId,
        title = title,
        members = members,
    )

    is Envelope.GroupRead -> PeerMessage.GroupRead(
        transportId = transportId,
        peerId = senderId,
        conversationId = conversationId,
        messageId = messageId,
        readers = readers,
        members = members,
    )

    is Envelope.GroupLeave -> PeerMessage.GroupLeave(
        transportId = transportId,
        peerId = senderId,
        conversationId = conversationId,
        memberId = memberId,
    )

    is Envelope.Text -> PeerMessage.Text(
        transportId = transportId,
        peerId = senderId,
        messageId = messageId,
        sentAt = sentAt,
        body = body,
        conversationId = conversationId,
    )

    is Envelope.Profile -> PeerMessage.Profile(
        transportId = transportId,
        peerId = senderId,
        displayName = displayName,
        protocol = PeerProtocol(protocol, capabilities),
    )

    is Envelope.ReadReceipt -> PeerMessage.ReadReceipt(
        transportId = transportId,
        peerId = senderId,
        messageId = messageId,
        conversationId = conversationId,
    )

    is Envelope.Typing -> PeerMessage.Typing(
        transportId = transportId,
        peerId = senderId,
        isTyping = isTyping,
    )
}
