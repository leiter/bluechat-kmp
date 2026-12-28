package com.bluechat.domain.model

import kotlinx.serialization.json.JsonObject

/**
 * Something a peer sent us, already decoded from the wire format.
 *
 * [transportId] is how we *reach* the peer right now -- a Bluetooth address on Android, a
 * CoreBluetooth UUID on iOS. It is not an identity: it changes under address randomisation and
 * means nothing to the other platform. [peerId] is the stable identity the peer told us about
 * itself, and is what conversations are keyed on.
 */
sealed interface PeerMessage {

    val transportId: String
    val peerId: String

    data class Text(
        override val transportId: String,
        override val peerId: String,
        /** Sender-assigned id, used to de-duplicate re-delivered messages. */
        val messageId: String,
        val sentAt: Long,
        val body: String,
        /** M2: the topic or group it belongs to; `null` for the direct chat with the sender. */
        val conversationId: String? = null,
    ) : PeerMessage

    /** Identity announcement, sent by both sides as soon as a connection comes up. */
    data class Profile(
        override val transportId: String,
        override val peerId: String,
        val displayName: String,
        /** What the peer's build can receive (M1); [PeerProtocol.LEGACY] for a build before M1. */
        val protocol: PeerProtocol = PeerProtocol.LEGACY,
    ) : PeerMessage

    /** The peer has read the message we sent with [messageId]. */
    data class ReadReceipt(
        override val transportId: String,
        override val peerId: String,
        val messageId: String,
        /**
         * M4 §4.4 step 4: the group it was read in, when the peer is a member telling its
         * host. Null for a direct chat or topic, where it comes straight from the author.
         */
        val conversationId: String? = null,
    ) : PeerMessage

    /**
     * M4 §4.4 step 4: a group's host telling us how many members have read a message of ours.
     *
     * A count, not the receipts: only a `Text` is signed by its author, so a relayed receipt
     * could not be believed. Trusting the host's arithmetic is less than trusting it to pass
     * the message on at all, which it already is.
     */
    data class GroupRead(
        override val transportId: String,
        override val peerId: String,
        val conversationId: String,
        val messageId: String,
        val readers: Int,
        val members: Int,
    ) : PeerMessage

    /**
     * M4 §4.5: the peer hosts a group and says we are in it.
     *
     * [peerId] is the host, which the gate has already proved is the peer on this link, so an
     * invite can only ever enrol us in a group of the sender's own.
     */
    /**
     * M6 §7: one event in an interaction. [peerId] is the **author**, which on an event the
     * host relayed is not the peer it arrived from -- the signature is what proves it.
     */
    data class Interaction(
        override val transportId: String,
        override val peerId: String,
        val conversationId: String?,
        val interactionId: String,
        val kind: String,
        val messageId: String,
        val sentAt: Long,
        val event: JsonObject,
    ) : PeerMessage

    /** M4 §4.3: what a topic of theirs, which we are in, is called. */
    data class ConversationUpdate(
        override val transportId: String,
        override val peerId: String,
        val conversationId: String,
        val title: String?,
    ) : PeerMessage

    /** M6: [memberId] has left [conversationId]. [peerId] is who said so -- the link's peer. */
    data class GroupLeave(
        override val transportId: String,
        override val peerId: String,
        val conversationId: String,
        val memberId: String,
    ) : PeerMessage

    data class GroupInvite(
        override val transportId: String,
        override val peerId: String,
        val conversationId: String,
        val title: String?,
        /** The other members, not counting us and not counting the host. */
        val members: List<String>,
    ) : PeerMessage

    /** Transient typing signal. Never persisted. */
    data class Typing(
        override val transportId: String,
        override val peerId: String,
        val isTyping: Boolean,
    ) : PeerMessage
}
