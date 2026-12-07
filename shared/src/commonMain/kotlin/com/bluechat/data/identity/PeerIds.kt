package com.bluechat.data.identity

import kotlin.io.encoding.Base64

/**
 * Peer ids after M3: the peer's Ed25519 public key in base64url without padding (D2).
 *
 * Builds before M3 used a random UUID, and such a peer is still let in until F0, as
 * "unverified" (D4). The two kinds can never be confused: a UUID is 36 characters with dashes,
 * a key 43 characters of base64url. That separation is what stops an unsigned peer from
 * claiming a verified contact's id -- see [LinkGate].
 */
object PeerIds {
    private val base64 = Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT)

    fun fromPublicKey(publicKey: ByteArray): String = base64.encode(publicKey)

    /** The public key [peerId] stands for, or `null` if it is not a key (a pre-M3 id). */
    fun publicKeyOf(peerId: String): ByteArray? =
        runCatching { base64.decode(peerId) }.getOrNull()?.takeIf { it.size == Ed25519.KEY_BYTES }

    /** Whether [peerId] is a public key, which is to say: whether it can be verified. */
    fun isKey(peerId: String): Boolean = publicKeyOf(peerId) != null

    /**
     * What two people compare to be sure they have each other's key (design §5.4): the first
     * 10 bytes of SHA-256 of the key, as five groups of four hex digits, e.g. `3F7A 91C2 0B4E
     * 77D1 A0C3`. 80 bits: finding another key with the same fingerprint is out of reach.
     * `null` for an id that is not a key.
     */
    fun fingerprint(peerId: String): String? {
        val key = publicKeyOf(peerId) ?: return null
        return Ed25519.sha256(key).take(FINGERPRINT_BYTES)
            .joinToString("") { (it.toInt() and 0xFF).toString(16).padStart(2, '0') }
            .uppercase()
            .chunked(4)
            .joinToString(" ")
    }

    private const val FINGERPRINT_BYTES = 10
}
