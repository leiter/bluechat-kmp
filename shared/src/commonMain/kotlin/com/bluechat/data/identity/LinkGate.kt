package com.bluechat.data.identity

import com.bluechat.data.protocol.Envelope
import com.bluechat.domain.identity.LocalIdentity
import com.bluechat.domain.model.PeerProtocol
import kotlin.io.encoding.Base64
import dev.whyoleg.cryptography.random.CryptographyRandom

/**
 * Decides who is at the other end of **one** link, and lets through only what that peer sent
 * (M3, design §5.2). One gate per connection, in every transport: `PeripheralServerCore` (per
 * client), `KableCentralController` (per link) and the simulated client.
 *
 * The handshake, the same in both directions:
 * ```
 * A → B   Hello(peerId = A's key, nonce A)
 * B → A   Hello(peerId = B's key, nonce B)
 * A → B   Profile(..., signature by A over the transcript with nonce B)
 * B → A   Profile(..., signature by B over the transcript with nonce A)
 * ```
 * Each side signs the other's fresh nonce, so a recorded profile is worthless on another link.
 *
 * **The rules [admit] enforces:**
 * - A signed profile is accepted only for the key its link's [Envelope.Hello] claimed, and only
 *   if the signature verifies against *our* nonce. Then the link is the peer's, verified.
 * - An unsigned profile is a build before M3 (D4: let in until F0, labelled "unverified").
 *   It is refused if its id is a key -- a key must prove itself, otherwise anyone could speak
 *   as a verified contact by leaving the signature out -- and refused on a link whose peer
 *   already sent a Hello, which would be a downgrade.
 * - Anything else is let through only once the link has a peer, and only under that peer's id.
 *   The `senderId` inside an envelope used to be believed as it stood.
 *
 * Not thread-safe: each transport calls it from the one place that decodes that link's frames.
 *
 * What this does not stop: a phone in the middle relaying both handshakes. That needs the
 * key exchange of F1.
 */
internal class LinkGate(
    private val identity: LocalIdentity,
    private val nonce: ByteArray = CryptographyRandom.nextBytes(NONCE_BYTES),
) {
    /** The peer's claim from its Hello: who it says it is and the nonce it wants signed. */
    private class Claim(val peerId: String, val nonce: ByteArray)

    private var claim: Claim? = null
    private var answeredLegacy = false

    /** Who this link is, once their profile was accepted; `null` before. */
    var peerId: String? = null
        private set

    /** Whether [peerId] proved it holds its key. `false` for a build before M3. */
    var verified: Boolean = false
        private set

    /** Whether the peer has said anything about itself yet (a Hello or a profile). */
    val handshakeStarted: Boolean get() = claim != null || peerId != null

    /** What [admit] decided about one envelope. */
    data class Admission(
        /** Pass this on to the app; `null` if the envelope was the handshake's or refused. */
        val deliver: Envelope?,
        /** Send the peer our [profile] now: it asked (Hello), or it is an older build. */
        val answerWithProfile: Boolean = false,
        /** Why it was refused, for the log; `null` if it was not. */
        val refused: String? = null,
        /**
         * The refusal is about who the peer is: a signature that does not verify, a key it
         * cannot prove, a second identity, a downgrade, or a message naming someone else. Worth
         * telling the user, unlike a message that merely arrived before the handshake.
         */
        val identityFailure: Boolean = false,
    )

    /** Ours, sent first on every new link. */
    fun hello(): Envelope.Hello = Envelope.Hello(senderId = identity.peerId, nonce = base64.encode(nonce))

    /**
     * Our profile for this link: signed over the peer's nonce once it sent a Hello, unsigned
     * for a build before M3, which sends no nonce and could not check a signature anyway.
     */
    fun profile(displayName: String): Envelope.Profile {
        val unsigned = Envelope.Profile(
            senderId = identity.peerId,
            displayName = displayName,
            protocol = PeerProtocol.LOCAL.version,
            capabilities = PeerProtocol.LOCAL.capabilities,
        )
        val theirs = claim ?: return unsigned
        val transcript = HandshakeTranscript.of(
            verifierNonce = theirs.nonce,
            verifierId = theirs.peerId,
            profile = unsigned,
        )
        return unsigned.copy(signature = base64.encode(identity.sign(transcript)))
    }

    /**
     * Takes up a link whose handshake finished in an earlier process: iOS kept the connection
     * while the app was terminated, and relaunched it (state restoration). Only for a link the
     * operating system itself carried over; the peer was proved then, on this same connection.
     */
    fun resume(peerId: String, verified: Boolean) {
        check(!handshakeStarted) { "resume() is for a new gate on a carried-over link" }
        this.peerId = peerId
        this.verified = verified
    }

    fun admit(envelope: Envelope): Admission = when (envelope) {
        is Envelope.Hello -> admitHello(envelope)
        is Envelope.Profile -> if (envelope.signature != null) admitSigned(envelope) else admitUnsigned(envelope)
        else -> when (peerId) {
            null -> Admission(deliver = null, refused = "${envelope.kind} before the handshake")
            envelope.senderId -> Admission(deliver = envelope)
            else -> refuse("${envelope.kind} naming ${envelope.senderId} on the link of $peerId")
        }
    }

    private fun admitHello(hello: Envelope.Hello): Admission {
        if (!PeerIds.isKey(hello.senderId)) return refuse("hello whose id is not a key")
        val nonce = runCatching { base64.decode(hello.nonce) }.getOrNull()
        if (nonce == null || nonce.size !in NONCE_BYTES..MAX_NONCE_BYTES) return refuse("hello with a malformed nonce")
        if (peerId != null && peerId != hello.senderId) return refuse("hello from a second identity on one link")
        claim = Claim(hello.senderId, nonce)
        return Admission(deliver = null, answerWithProfile = true)
    }

    private fun admitSigned(profile: Envelope.Profile): Admission {
        val claimed = claim ?: return refuse("signed profile without a hello")
        if (profile.senderId != claimed.peerId) return refuse("profile for another id than its hello")
        val publicKey = PeerIds.publicKeyOf(profile.senderId) ?: return refuse("profile whose id is not a key")
        val signature = runCatching { base64.decode(profile.signature!!) }.getOrNull()
            ?: return refuse("profile with a malformed signature")
        val transcript = HandshakeTranscript.of(verifierNonce = nonce, verifierId = identity.peerId, profile = profile)
        if (!Ed25519.verify(publicKey, transcript, signature)) return refuse("profile whose signature does not verify")
        peerId = profile.senderId
        verified = true
        return Admission(deliver = profile)
    }

    private fun admitUnsigned(profile: Envelope.Profile): Admission {
        if (claim != null) return refuse("unsigned profile after a hello")
        if (PeerIds.isKey(profile.senderId)) return refuse("unsigned profile claiming a key")
        if (peerId != null && peerId != profile.senderId) return refuse("profile from a second identity on one link")
        peerId = profile.senderId
        val answer = !answeredLegacy
        answeredLegacy = true
        return Admission(deliver = profile, answerWithProfile = answer)
    }

    private fun refuse(why: String) = Admission(deliver = null, refused = why, identityFailure = true)

    private val Envelope.kind: String get() = this::class.simpleName ?: "message"

    companion object {
        const val NONCE_BYTES = 16
        private const val MAX_NONCE_BYTES = 64
        private val base64 = Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT)
    }
}

/**
 * The bytes a profile's signature covers. Every field is length-prefixed, so no two different
 * transcripts serialise alike. Binding the verifier's nonce makes the signature good for this
 * link only; binding the verifier's id, for this peer only; and the name and capabilities are
 * covered so a relay cannot change what the peer said about itself.
 */
internal object HandshakeTranscript {
    private const val CONTEXT = "bluechat-handshake-v1"

    fun of(verifierNonce: ByteArray, verifierId: String, profile: Envelope.Profile): ByteArray {
        val parts = listOf(
            CONTEXT.encodeToByteArray(),
            verifierNonce,
            verifierId.encodeToByteArray(),
            profile.senderId.encodeToByteArray(),
            profile.displayName.encodeToByteArray(),
            profile.protocol.toString().encodeToByteArray(),
            profile.capabilities.sorted().joinToString(",").encodeToByteArray(),
        )
        val out = ArrayList<Byte>()
        for (part in parts) {
            val n = part.size
            out += (n ushr 24).toByte(); out += (n ushr 16).toByte(); out += (n ushr 8).toByte(); out += n.toByte()
            part.forEach { out += it }
        }
        return out.toByteArray()
    }
}
