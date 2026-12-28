package com.bluechat.data.protocol

import com.bluechat.domain.model.PeerProtocol
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.json.JsonObject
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

    /**
     * What a group's **host relays** to the other members and holds for whoever was away.
     *
     * A chat message and an interaction event travel the same road and need the same four
     * things of it: which conversation they are in, an id so a re-delivery is dropped, the
     * author's clock for the spool to compare against `Sync.since`, and a signature, because
     * the host could otherwise rewrite or invent one (D10). One interface, so the relay is
     * written once rather than once per kind.
     */
    sealed interface Relayable : Envelope {
        val conversationId: String?
        val messageId: String
        val sentAt: Long
        val authorSignature: String?
    }

    /** A chat message. */
    @Serializable
    @SerialName("text")
    data class Text(
        override val senderId: String,
        /** Sender-assigned id, so the receiver can de-duplicate and later acknowledge it. */
        override val messageId: String,
        /** Sender's clock, epoch millis. */
        override val sentAt: Long,
        val body: String,
        /**
         * M2: the topic or group this belongs to; `null` for the direct chat with the sender.
         * Left out of the JSON when `null`, so a direct message is byte-for-byte what a build
         * before M2 sends. A build before M2 ignores the field and files the message in the
         * direct chat, which is why it is only sent to peers that announce `conversations`.
         */
        @EncodeDefault(EncodeDefault.Mode.NEVER)
        override val conversationId: String? = null,
        /**
         * M4 (D10): the author's signature over this message, for a **group** message only,
         * where the host relays it and so could otherwise rewrite it or invent one. Made by
         * `AuthorSignature`, which documents what it does and does not protect. Left out of
         * the JSON when `null`, so a direct message stays byte-for-byte what earlier builds
         * send; only a peer announcing `groups` is sent one.
         */
        @EncodeDefault(EncodeDefault.Mode.NEVER)
        override val authorSignature: String? = null,
    ) : Relayable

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
        /**
         * M3: the sender's signature (base64url) over the handshake transcript, which includes
         * the *receiver's* nonce from its [Hello] -- see `HandshakeTranscript`. `null` from a
         * build before M3, and when answering one: it sent no nonce to sign. Left out of the
         * JSON when `null`.
         */
        @EncodeDefault(EncodeDefault.Mode.NEVER)
        val signature: String? = null,
    ) : Envelope

    /**
     * M3: the first thing each side sends on a new link. Claims an identity ([senderId], a
     * public key) and carries a fresh [nonce], which the other side must sign in its
     * [Profile] to prove it holds that key. A build before M3 drops this type unread, sends its
     * unsigned profile as before, and is let in as "unverified" (D4).
     */
    @Serializable
    @SerialName("hello")
    data class Hello(
        override val senderId: String,
        /** base64url, [com.bluechat.data.identity.LinkGate.NONCE_BYTES] random bytes. */
        val nonce: String,
        /**
         * F1: a fresh X25519 public key for this link (base64url, 32 bytes). With both sides'
         * keys, the profiles' signatures cover them and the link is sealed. An M3 build ignores
         * the field; left out of the JSON when `null`.
         */
        @EncodeDefault(EncodeDefault.Mode.NEVER)
        val ephemeralKey: String? = null,
    ) : Envelope

    /**
     * F1: any other envelope, encrypted for this link (`doc/design-f1-encryption.md`). [box] is
     * base64url of nonce ‖ ChaCha20-Poly1305 ciphertext ‖ tag over the inner envelope's JSON,
     * with [seq] as associated data. Sent only to a peer whose signed profile announced
     * [PeerProtocol.SEALED]; the outer [senderId] is routing only, the inner one is what the
     * gate checks.
     */
    @Serializable
    @SerialName("sealed")
    data class Sealed(
        override val senderId: String,
        val seq: Long,
        val box: String,
    ) : Envelope

    /**
     * M4 §4.5: the host telling somebody they are in a group it hosts.
     *
     * Without this a group reaches nobody. A member that has never heard of a group files a
     * message naming it as a *topic* with whoever sent it, so the host's own messages land in
     * the wrong kind of conversation and every other member's relayed message is dropped as
     * coming from a non-member -- membership being the only thing between a group and a
     * stranger (see `IncomingMessageCoordinator.conversationFor`).
     *
     * Trusted only as far as the link: the gate has already proved [senderId] is the peer on
     * the other end, and an invite says no more than "I host this group and you are in it",
     * which is that peer's own business to declare. It cannot name a different host.
     */
    /**
     * M4 §4.3: telling the other person what a topic of ours is called.
     *
     * A topic's id travels on every message in it, but its *name* travelled nowhere, so a
     * topic somebody started with you appeared as a second row labelled with their name --
     * identical to the direct chat, which is the confusion a topic's name exists to prevent
     * (#43).
     *
     * Trusted only as far as the link, like an invite: the gate has proved [senderId] is the
     * peer on the other end, and this says no more than "a topic of mine that you are in is
     * called X". It carries no owner, because the owner is the sender; and the receiving side
     * applies it only to a topic that peer owns, so nobody can rename a topic of ours.
     */
    /**
     * M6 §7: one event in an interaction -- a vote, later an estimate or a move in a game.
     *
     * [event] stays JSON here on purpose: a build that does not know [kind], or a newer event
     * within a kind it does know, keeps it rather than failing to read the conversation.
     * [sentAt] and [authorSignature] are not in §7's sketch and follow from the relay, exactly
     * as `Text`'s do -- see `doc/design-m6-votes.md`.
     */
    @Serializable
    @SerialName("interaction")
    data class Interaction(
        override val senderId: String,
        val interactionId: String,
        val kind: String,
        /** Sender-assigned, so a re-delivered event is dropped. As for `Text`. */
        override val messageId: String,
        /** The author's clock. What the spool compares against `Sync.since`. */
        override val sentAt: Long,
        val event: JsonObject,
        /** Absent for the direct chat with the sender, as for `Text`. */
        @EncodeDefault(EncodeDefault.Mode.NEVER)
        override val conversationId: String? = null,
        /** The author's signature, for a group's events, which the host relays (D10). */
        @EncodeDefault(EncodeDefault.Mode.NEVER)
        override val authorSignature: String? = null,
    ) : Relayable

    @Serializable
    @SerialName("conversation-update")
    data class ConversationUpdate(
        override val senderId: String,
        val conversationId: String,
        val title: String?,
    ) : Envelope

    /**
     * M6: [memberId] is no longer in [conversationId].
     *
     * Sent by a member to its host to announce its *own* departure, and by a host to the rest
     * so they agree about who is in the group. Not relayed with an author's signature like a
     * message: membership is the host's word in either direction (`GroupDeparture`), and a host
     * that wanted somebody gone could already achieve it by not relaying them.
     */
    @Serializable
    @SerialName("group-leave")
    data class GroupLeave(
        override val senderId: String,
        val conversationId: String,
        val memberId: String,
    ) : Envelope

    @Serializable
    @SerialName("group-invite")
    data class GroupInvite(
        override val senderId: String,
        val conversationId: String,
        val title: String?,
        /**
         * The group's other members, **not counting the recipient**, and not counting the host,
         * which is [senderId]. The recipient stores the two together: that list is exactly who
         * it may accept a group message from.
         */
        val members: List<String>,
    ) : Envelope

    /**
     * M4 §4.4 (D3): "tell me what I missed in this group". A member sends one per group it is
     * in when a link to that group's host comes up, and the host answers with every message it
     * holds that is newer than [since].
     *
     * Only the host answers, and only to a member of that group -- a group's history is not
     * public, and an unsigned request names no more than who is asking.
     */
    @Serializable
    @SerialName("sync")
    data class Sync(
        override val senderId: String,
        val conversationId: String,
        /**
         * The author's clock on the newest message this member already has, epoch millis; 0
         * when it has none. The host sends what is strictly newer, so a member that is up to
         * date is told nothing.
         */
        val since: Long,
    ) : Envelope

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
        /**
         * M4 §4.2: the group this acknowledges a message in, which a member sends to the
         * **host** -- the author may not be connected, and in a group only the host is.
         * `null` for a direct chat or a topic, where the receipt goes straight to the author,
         * which is what every build before M4 sends.
         */
        @EncodeDefault(EncodeDefault.Mode.NEVER)
        val conversationId: String? = null,
    ) : Envelope

    /**
     * M4 §4.4 step 4: how many members of a group have read one of the author's messages, sent
     * by the **host** to that author. This is what makes "Read by 3 of 5" possible.
     *
     * A count and not the receipts themselves, because a relayed receipt could not be believed:
     * it would arrive naming a reader who is not the link's peer, and only a `Text` carries an
     * author's signature (D10). So the host counts, and the author is told a number.
     *
     * That means **the host is trusted to count honestly**. It already relays every message and
     * could simply drop one, so a dishonest count is strictly less harmful than what the
     * topology already allows; see the design note in §4.4.
     */
    @Serializable
    @SerialName("group-read")
    data class GroupRead(
        override val senderId: String,
        val conversationId: String,
        val messageId: String,
        /** How many members other than the author have read it. */
        val readers: Int,
        /** How many members other than the author there are, so the count has a denominator. */
        val members: Int,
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
