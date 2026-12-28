package com.bluechat.data.identity

import com.bluechat.data.protocol.Envelope
import com.bluechat.data.protocol.ProtocolCodec
import kotlinx.serialization.json.JsonObject
import com.bluechat.domain.identity.LocalIdentity
import kotlin.io.encoding.Base64

/**
 * Length-prefixed concatenation, so that no two different field lists can produce the same
 * bytes. Shared by [HandshakeTranscript] and [AuthorSignature]: both sign a list of strings,
 * and joining them with a separator would let one field impersonate two.
 */
internal fun lengthPrefixed(vararg parts: ByteArray): ByteArray {
    val out = ArrayList<Byte>()
    for (part in parts) {
        val n = part.size
        out += (n ushr 24).toByte(); out += (n ushr 16).toByte(); out += (n ushr 8).toByte(); out += n.toByte()
        part.forEach { out += it }
    }
    return out.toByteArray()
}

/**
 * Binds a group message to the person who wrote it (M4 §4.4, decision D10).
 *
 * A group is hosted: a member's message reaches the others only because the host relays it.
 * The host has to **open and re-seal** it on the way, because `LinkGate` mints one ephemeral
 * key per link and members never share a session -- so the host necessarily reads every group
 * message, and without this signature it could also rewrite one, or invent a message from any
 * member, undetectably. `Envelope.Text` carries no other proof of authorship.
 *
 * The signature is made once, by the author, and travels unchanged through the relay. It is
 * what lets [LinkGate] admit an envelope whose `senderId` is **not** the link's peer -- the one
 * case in the whole protocol where that is allowed, and only with a signature that verifies.
 *
 * Verifying needs no key lookup and no earlier contact with the author: since M3 a peer id *is*
 * the author's Ed25519 public key ([PeerIds.publicKeyOf]). So a member can check a message from
 * someone it has never connected to, which is exactly the group case.
 *
 * What this does **not** give: the host can still drop a message, keep it from some members,
 * replay one (de-duplication by `(conversationId, senderId, messageUuid)` bounds that) and, as
 * the group's owner, change who is in it. It cannot forge, edit, or backdate -- `sentAt` is
 * inside the transcript.
 */
internal object AuthorSignature {
    /**
     * **v2 since M6.** The transcript now names which kind of envelope the payload is, so a
     * message's body can never produce the same bytes as an event's. That changes the bytes for
     * a *message* too, so a v1 build and a v2 build cannot verify each other's group messages.
     * Acceptable only because no build has left the test phones (the F0 release gate): after
     * F0, a change here needs both versions accepted for a while.
     */
    private const val CONTEXT = "bluechat-group-message-v2"

    /** Which kind of envelope the payload belongs to, so neither can be read as the other. */
    private const val TEXT = "text"
    private const val INTERACTION = "interaction"

    private val base64 = Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT)

    /** [text] with this phone's signature over it. The author calls this, once, when sending. */
    fun sign(identity: LocalIdentity, text: Envelope.Text): Envelope.Text =
        text.copy(authorSignature = base64.encode(identity.sign(transcriptOf(text))))

    /** The same for an interaction event (M6), which a group's host relays exactly as it does a message. */
    fun sign(identity: LocalIdentity, event: Envelope.Interaction): Envelope.Interaction =
        event.copy(authorSignature = base64.encode(identity.sign(transcriptOf(event))))

    /**
     * Whether [text] carries a signature that verifies against its own `senderId`.
     *
     * False when there is no signature, when the `senderId` is not a key (a build before M3
     * cannot sign, so it can never be relayed) or when the bytes do not check out.
     */
    fun verifies(envelope: Envelope.Relayable): Boolean {
        val signature = envelope.authorSignature
            ?.let { runCatching { base64.decode(it) }.getOrNull() }
            ?: return false
        val publicKey = PeerIds.publicKeyOf(envelope.senderId) ?: return false
        return Ed25519.verify(publicKey, transcriptOf(envelope), signature)
    }

    /**
     * Everything a receiver must be sure of, and nothing that changes in the relay. The
     * signature is not part of it, so [sign] and [verifies] build the same bytes.
     */
    private fun transcriptOf(envelope: Envelope.Relayable): ByteArray = lengthPrefixed(
        CONTEXT.encodeToByteArray(),
        // A group message always carries one; the empty string keeps the shape total.
        (envelope.conversationId ?: "").encodeToByteArray(),
        envelope.senderId.encodeToByteArray(),
        envelope.messageId.encodeToByteArray(),
        envelope.sentAt.toString().encodeToByteArray(),
        // The kind-specific part, length-prefixed like the rest, so a message's body can never
        // produce the same bytes as an event's -- the `kind` field is what separates them, and
        // `lengthPrefixed` is what stops one field from reading as two.
        *payloadOf(envelope),
    )

    /**
     * What each kind of relayed envelope puts its own weight on.
     *
     * An event's body is signed as its **re-encoded JSON**. That holds because `JsonObject`
     * keeps document order and the codec writes no whitespace, so a decoded body re-encodes to
     * the bytes it arrived as. It would stop holding for a body whose numbers could be written
     * two ways (`1` and `1.0`); every event this build sends has string fields only, and an
     * event that fails to verify is dropped rather than mis-attributed, so the failure mode is
     * safe either way.
     */
    private fun payloadOf(envelope: Envelope.Relayable): Array<ByteArray> = when (envelope) {
        is Envelope.Text -> arrayOf(
            TEXT.encodeToByteArray(),
            envelope.body.encodeToByteArray(),
        )

        is Envelope.Interaction -> arrayOf(
            INTERACTION.encodeToByteArray(),
            envelope.interactionId.encodeToByteArray(),
            envelope.kind.encodeToByteArray(),
            ProtocolCodec.json.encodeToString(JsonObject.serializer(), envelope.event)
                .encodeToByteArray(),
        )
    }
}
