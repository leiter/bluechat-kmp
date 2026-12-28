package com.bluechat.data.identity

import com.bluechat.data.ble.RememberedSession
import com.bluechat.data.protocol.Envelope
import com.bluechat.data.protocol.ProtocolCodec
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
 * **F1** (`doc/design-f1-encryption.md`): each Hello also carries a fresh X25519 key. With both
 * keys, the signatures cover them too (transcript v2), so a phone in the middle cannot swap in
 * its own. Between two builds that announce [PeerProtocol.SEALED], the link is then sealed:
 * [seal] encrypts what we send, [admit] opens what arrives and refuses anything else but the
 * handshake in plaintext. A peer announcing `sealed` without having sent a key is a downgrade,
 * and refused. A verified M3 build gets in unsealed, like D4 for older ones (D8).
 *
 * The peer's keys are authenticated only by its signed profile: nothing may be sent before
 * [peerId] is set, sealed or not. The transports wait for both profiles.
 */
internal class LinkGate(
    private val identity: LocalIdentity,
    private val nonce: ByteArray = CryptographyRandom.nextBytes(NONCE_BYTES),
    /** `false` only to play an M3 build in tests: no key in the Hello, no `sealed` announced. */
    private val sealing: Boolean = true,
) {
    /** The peer's claim from its Hello: who it says it is, the nonce it wants signed, its key. */
    private class Claim(val peerId: String, val nonce: ByteArray, val ephemeralKey: ByteArray?)

    private val ephemeral = if (sealing) SessionCrypto.newEphemeralKey() else null

    /** Set with [peerId] when both sides seal; never changes after that. */
    private var session: LinkSession? = null

    /** Whether this link is sealed (F1). Known once [peerId] is. */
    val sealed: Boolean get() = session != null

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
    fun hello(): Envelope.Hello = Envelope.Hello(
        senderId = identity.peerId,
        nonce = base64.encode(nonce),
        ephemeralKey = ephemeral?.publicKey?.let(base64::encode),
    )

    /**
     * Our profile for this link: signed over the peer's nonce once it sent a Hello, unsigned
     * for a build before M3, which sends no nonce and could not check a signature anyway.
     */
    fun profile(displayName: String): Envelope.Profile {
        val unsigned = Envelope.Profile(
            senderId = identity.peerId,
            displayName = displayName,
            protocol = PeerProtocol.LOCAL.version,
            capabilities = if (sealing) PeerProtocol.LOCAL.capabilities else PeerProtocol.LOCAL.capabilities - PeerProtocol.SEALED,
        )
        val theirs = claim ?: return unsigned
        val transcript = HandshakeTranscript.of(
            verifierNonce = theirs.nonce,
            verifierId = theirs.peerId,
            profile = unsigned,
            ephemeralKeys = bothKeys(verifier = theirs.ephemeralKey, signer = ephemeral?.publicKey),
        )
        return unsigned.copy(signature = base64.encode(identity.sign(transcript)))
    }

    /**
     * Takes up a link whose handshake finished in an earlier process: iOS kept the connection
     * while the app was terminated, and relaunched it (state restoration). Only for a link the
     * operating system itself carried over; the peer was proved then, on this same connection.
     */
    /** @return `false` if [session] cannot be restored: the link cannot be taken up sealed. */
    fun resume(peerId: String, verified: Boolean, session: RememberedSession? = null): Boolean {
        check(!handshakeStarted) { "resume() is for a new gate on a carried-over link" }
        val restored = session?.let { LinkSession.resume(it) ?: return false }
        this.peerId = peerId
        this.verified = verified
        this.session = restored
        return true
    }

    /** The session to remember for a relaunch (iOS); `null` on an unsealed link. */
    fun exportSession(): RememberedSession? = session?.export()

    /**
     * What goes on the wire for [envelope]: sealed on a sealed link, as it is otherwise. The
     * handshake itself is never sealed. Call only once [peerId] is set.
     */
    fun seal(envelope: Envelope): Envelope {
        if (envelope is Envelope.Hello || envelope is Envelope.Profile) return envelope
        val session = session ?: return envelope
        val (seq, box) = session.seal(ProtocolCodec.json.encodeToString<Envelope>(envelope).encodeToByteArray())
        return Envelope.Sealed(senderId = identity.peerId, seq = seq, box = base64.encode(box))
    }

    fun admit(envelope: Envelope): Admission = when (envelope) {
        is Envelope.Hello -> admitHello(envelope)
        is Envelope.Profile -> if (envelope.signature != null) admitSigned(envelope) else admitUnsigned(envelope)
        else -> when {
            peerId == null -> Admission(deliver = null, refused = "${envelope.kind} before the handshake")
            envelope is Envelope.Sealed -> open(envelope)
            sealed -> refuse("${envelope.kind} in plaintext on a sealed link")
            else -> fromPeer(envelope)
        }
    }

    /**
     * Who may speak on this link: its peer, or -- for something a group's host relayed -- an
     * author who signed it (M4, D10).
     *
     * The second case is the one place in the protocol where an envelope's own `senderId` is
     * believed over the link's. It is not a hole in the rule: [AuthorSignature.verifies] checks
     * the bytes against the key that *is* that id, so the guarantee is end-to-end rather than
     * hop-by-hop, which is stronger than this rule gives for anything else. A relayed message
     * always belongs to a conversation, so a foreign sender without one stays refused -- that
     * would be a host injecting a direct message in someone else's name.
     *
     * `Relayable` and not `Text`: an interaction event (M6) is relayed by the host on exactly
     * the same terms and carries the same signature. Anything that becomes relayable later is
     * admitted here by being relayable, which is the point of the interface -- but note that
     * makes `Relayable` a security boundary: adding an envelope to it grants its senders this
     * exemption.
     *
     * Whether the author is actually in that conversation is the coordinator's business, as it
     * already is for topics: this decides who wrote it, not who is entitled to be heard.
     */
    private fun fromPeer(envelope: Envelope): Admission = when {
        envelope.senderId == peerId -> Admission(deliver = envelope)
        envelope is Envelope.Relayable && envelope.conversationId != null &&
            AuthorSignature.verifies(envelope) -> Admission(deliver = envelope)
        else -> refuse("${envelope.kind} naming ${envelope.senderId} on the link of $peerId")
    }

    private fun open(sealed: Envelope.Sealed): Admission {
        val session = session ?: return refuse("sealed envelope on a link that is not sealed")
        val box = runCatching { base64.decode(sealed.box) }.getOrNull() ?: return refuse("malformed sealed envelope")
        val plaintext = session.open(sealed.seq, box).getOrElse { return refuse("sealed envelope: ${it.message}") }
        val inner = runCatching { ProtocolCodec.json.decodeFromString<Envelope>(plaintext.decodeToString()) }
            // It opened, so the peer sent it: a type this build does not know yet, dropped as in plaintext.
            .getOrElse { return Admission(deliver = null, refused = "sealed envelope of an unknown kind") }
        if (inner is Envelope.Hello || inner is Envelope.Profile || inner is Envelope.Sealed) {
            return refuse("${inner.kind} inside a sealed envelope")
        }
        return fromPeer(inner)
    }

    private fun admitHello(hello: Envelope.Hello): Admission {
        if (!PeerIds.isKey(hello.senderId)) return refuse("hello whose id is not a key")
        val nonce = runCatching { base64.decode(hello.nonce) }.getOrNull()
        if (nonce == null || nonce.size !in NONCE_BYTES..MAX_NONCE_BYTES) return refuse("hello with a malformed nonce")
        if (peerId != null && peerId != hello.senderId) return refuse("hello from a second identity on one link")
        val ephemeralKey = hello.ephemeralKey?.let { key ->
            runCatching { base64.decode(key) }.getOrNull()?.takeIf { it.size == SessionCrypto.KEY_BYTES }
                ?: return refuse("hello with a malformed key")
        }
        // Playing an M3 build, which would not have read the field.
        claim = Claim(hello.senderId, nonce, ephemeralKey.takeIf { sealing })
        return Admission(deliver = null, answerWithProfile = true)
    }

    private fun admitSigned(profile: Envelope.Profile): Admission {
        // A signed profile is sent once per link, in the handshake. A second one is a replay
        // (it still verifies against our nonce): taking it would derive the session again,
        // with an empty replay window, and let every earlier sealed message in once more.
        if (peerId != null) return refuse("a second signed profile on one link")
        val claimed = claim ?: return refuse("signed profile without a hello")
        if (profile.senderId != claimed.peerId) return refuse("profile for another id than its hello")
        val publicKey = PeerIds.publicKeyOf(profile.senderId) ?: return refuse("profile whose id is not a key")
        val signature = runCatching { base64.decode(profile.signature!!) }.getOrNull()
            ?: return refuse("profile with a malformed signature")
        val transcript = HandshakeTranscript.of(
            verifierNonce = nonce,
            verifierId = identity.peerId,
            profile = profile,
            ephemeralKeys = bothKeys(verifier = ephemeral?.publicKey, signer = claimed.ephemeralKey),
        )
        if (!Ed25519.verify(publicKey, transcript, signature)) return refuse("profile whose signature does not verify")
        // The capabilities are signed: a relay cannot have removed "sealed" -- but it can strip
        // both Hellos' keys, which leaves a valid v1 transcript. That is the downgrade to catch.
        if (sealing && PeerProtocol.SEALED in profile.capabilities) {
            val own = ephemeral!!
            val theirKey = claimed.ephemeralKey ?: return refuse("profile that seals, after a hello without a key")
            val secret = own.agree(theirKey) ?: return refuse("hello with an unusable key")
            session = LinkSession.derive(secret, own.publicKey, theirKey) ?: return refuse("hello echoing our own key")
        }
        peerId = profile.senderId
        verified = true
        return Admission(deliver = profile)
    }

    /** Both ephemeral keys for a v2 transcript, or `null` (v1) unless both Hellos carried one. */
    private fun bothKeys(verifier: ByteArray?, signer: ByteArray?): Pair<ByteArray, ByteArray>? =
        if (verifier != null && signer != null) verifier to signer else null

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

    /** F1: when both Hellos carried an ephemeral key, both are signed too. */
    private const val CONTEXT_V2 = "bluechat-handshake-v2"

    /** [ephemeralKeys]: the verifier's key, then the signer's; `null` for a v1 transcript. */
    fun of(
        verifierNonce: ByteArray,
        verifierId: String,
        profile: Envelope.Profile,
        ephemeralKeys: Pair<ByteArray, ByteArray>? = null,
    ): ByteArray {
        val parts = listOfNotNull(
            (if (ephemeralKeys == null) CONTEXT else CONTEXT_V2).encodeToByteArray(),
            verifierNonce,
            verifierId.encodeToByteArray(),
            profile.senderId.encodeToByteArray(),
            profile.displayName.encodeToByteArray(),
            profile.protocol.toString().encodeToByteArray(),
            profile.capabilities.sorted().joinToString(",").encodeToByteArray(),
            ephemeralKeys?.first,
            ephemeralKeys?.second,
        )
        return lengthPrefixed(*parts.toTypedArray())
    }
}
