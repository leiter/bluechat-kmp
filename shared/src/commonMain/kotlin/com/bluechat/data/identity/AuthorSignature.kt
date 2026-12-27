package com.bluechat.data.identity

import com.bluechat.data.protocol.Envelope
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
    private const val CONTEXT = "bluechat-group-message-v1"

    private val base64 = Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT)

    /** [text] with this phone's signature over it. The author calls this, once, when sending. */
    fun sign(identity: LocalIdentity, text: Envelope.Text): Envelope.Text =
        text.copy(authorSignature = base64.encode(identity.sign(transcriptOf(text))))

    /**
     * Whether [text] carries a signature that verifies against its own `senderId`.
     *
     * False when there is no signature, when the `senderId` is not a key (a build before M3
     * cannot sign, so it can never be relayed) or when the bytes do not check out.
     */
    fun verifies(text: Envelope.Text): Boolean {
        val signature = text.authorSignature
            ?.let { runCatching { base64.decode(it) }.getOrNull() }
            ?: return false
        val publicKey = PeerIds.publicKeyOf(text.senderId) ?: return false
        return Ed25519.verify(publicKey, transcriptOf(text), signature)
    }

    /**
     * Everything a receiver must be sure of, and nothing that changes in the relay. The
     * signature is not part of it, so [sign] and [verifies] build the same bytes.
     */
    private fun transcriptOf(text: Envelope.Text): ByteArray = lengthPrefixed(
        CONTEXT.encodeToByteArray(),
        // A group message always carries one; the empty string keeps the shape total.
        (text.conversationId ?: "").encodeToByteArray(),
        text.senderId.encodeToByteArray(),
        text.messageId.encodeToByteArray(),
        text.sentAt.toString().encodeToByteArray(),
        text.body.encodeToByteArray(),
    )
}
