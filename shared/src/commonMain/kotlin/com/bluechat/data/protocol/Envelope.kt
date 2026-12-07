package com.bluechat.data.protocol

import com.bluechat.domain.model.PeerProtocol
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * What actually travels between two installs.
 *
 * Before this existed the payload *was* the message text, so there was nowhere to put a sender
 * identity, a message id, or anything that is not chat content. Adding a case here is how
 * receipts, typing indicators and attachments get introduced later -- the polymorphic
 * discriminator means an older build simply ignores a case it does not know (see
 * [ProtocolCodec.decode]).
 */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
sealed interface Envelope {

    /** Stable per-install identity of the sender. Survives Bluetooth address randomisation. */
    val senderId: String

    /** A chat message. */
    @Serializable
    @SerialName("text")
    data class Text(
        override val senderId: String,
        /** Sender-assigned id, so the receiver can de-duplicate and later acknowledge it. */
        val messageId: String,
        /** Sender's clock, epoch millis. */
        val sentAt: Long,
        val body: String,
        /**
         * M2: the topic or group this belongs to; `null` for the direct chat with the sender.
         * Left out of the JSON when `null`, so a direct message is byte-for-byte what a build
         * before M2 sends. A build before M2 ignores the field and files the message in the
         * direct chat, which is why it is only sent to peers that announce `conversations`.
         */
        @EncodeDefault(EncodeDefault.Mode.NEVER)
        val conversationId: String? = null,
    ) : Envelope

    /**
     * Sent on connect so the peer learns who we are. This is what lets conversations be keyed
     * on a stable identity instead of a MAC address, and it removes the need to broadcast the
     * display name by renaming the phone's Bluetooth adapter.
     */
    @Serializable
    @SerialName("profile")
    data class Profile(
        override val senderId: String,
        val displayName: String,
        /**
         * M1. Both default to what a build from before M1 means by sending neither, so an old
         * profile decodes as [PeerProtocol.LEGACY]. Build an outgoing profile with [announce],
         * never with these defaults.
         */
        val protocol: Int = PeerProtocol.LEGACY.version,
        val capabilities: Set<String> = PeerProtocol.LEGACY.capabilities,
    ) : Envelope {
        companion object {
            /** Our own profile, announcing what this build can receive. */
            fun announce(senderId: String, displayName: String) = Profile(
                senderId = senderId,
                displayName = displayName,
                protocol = PeerProtocol.LOCAL.version,
                capabilities = PeerProtocol.LOCAL.capabilities,
            )
        }
    }

    /**
     * Acknowledges that a message was read. Carries the id the sender assigned in [Text], so
     * the two sides agree on what is being acknowledged without relying on ordering.
     *
     * Ported from Phase 9's `BleMessageProtocol.TYPE_READ_RECEIPT`, which sent a bare uuid
     * behind a one-byte tag. The behaviour is the same; it now rides the framed protocol, so
     * it is no longer limited to what fits in a single unnegotiated 20-byte write.
     */
    @Serializable
    @SerialName("read")
    data class ReadReceipt(
        override val senderId: String,
        val messageId: String,
    ) : Envelope

    /**
     * Transient "peer is typing" signal. Deliberately carries no id and is never persisted:
     * it is only meaningful while the connection is up.
     *
     * Ported from Phase 9's `BleMessageProtocol.TYPE_TYPING_INDICATOR`.
     */
    @Serializable
    @SerialName("typing")
    data class Typing(
        override val senderId: String,
        val isTyping: Boolean,
    ) : Envelope
}
