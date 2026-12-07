package com.bluechat.data.identity

import dev.whyoleg.cryptography.BinarySize.Companion.bytes
import dev.whyoleg.cryptography.CryptographyProvider
import dev.whyoleg.cryptography.algorithms.ChaCha20Poly1305
import dev.whyoleg.cryptography.algorithms.HKDF
import dev.whyoleg.cryptography.algorithms.SHA256
import dev.whyoleg.cryptography.algorithms.XDH

/**
 * The F1 primitives (`doc/design-f1-encryption.md`), over raw bytes, so nothing else touches the
 * crypto library: X25519 for the per-link key exchange, HKDF-SHA256 to turn it into two keys,
 * ChaCha20-Poly1305 to seal. BouncyCastle on Android, CryptoKit on iOS, as for [Ed25519].
 */
internal object SessionCrypto {
    const val KEY_BYTES = 32

    private val provider get() = CryptographyProvider.Default

    /** A fresh X25519 key pair for one link. Never stored. */
    class EphemeralKey internal constructor(private val private: XDH.PrivateKey, val publicKey: ByteArray) {
        /** The shared secret with [peerPublicKey]; `null` for a malformed or low-order key. */
        fun agree(peerPublicKey: ByteArray): ByteArray? {
            if (peerPublicKey.size != KEY_BYTES) return null
            val secret = runCatching {
                val peer = provider.get(XDH).publicKeyDecoder(XDH.Curve.X25519)
                    .decodeFromByteArrayBlocking(XDH.PublicKey.Format.RAW, peerPublicKey)
                private.sharedSecretGenerator().generateSharedSecretToByteArrayBlocking(peer)
            }.getOrNull() ?: return null
            // A low-order point gives all zeros (RFC 7748 §6.1): no secret at all.
            return secret.takeUnless { bytes -> bytes.all { it == 0.toByte() } }
        }
    }

    fun newEphemeralKey(): EphemeralKey {
        val pair = provider.get(XDH).keyPairGenerator(XDH.Curve.X25519).generateKeyBlocking()
        return EphemeralKey(pair.privateKey, pair.publicKey.encodeToByteArrayBlocking(XDH.PublicKey.Format.RAW))
    }

    /** For the RFC 7748 vectors only: a key pair from a known private scalar. */
    internal fun ephemeralKeyFrom(privateKey: ByteArray): EphemeralKey {
        val private = provider.get(XDH).privateKeyDecoder(XDH.Curve.X25519)
            .decodeFromByteArrayBlocking(XDH.PrivateKey.Format.RAW, privateKey)
        return EphemeralKey(private, private.getPublicKeyBlocking().encodeToByteArrayBlocking(XDH.PublicKey.Format.RAW))
    }

    fun hkdfSha256(secret: ByteArray, salt: ByteArray, info: ByteArray, length: Int): ByteArray =
        provider.get(HKDF).secretDerivation(SHA256, length.bytes, salt, info).deriveSecretToByteArrayBlocking(secret)

    /** One direction's ChaCha20-Poly1305 key. */
    class SealingKey(raw: ByteArray) {
        private val cipher = provider.get(ChaCha20Poly1305).keyDecoder()
            .decodeFromByteArrayBlocking(ChaCha20Poly1305.Key.Format.RAW, raw)
            .cipher()

        /** A random 96-bit nonce, then the ciphertext and its 16-byte tag. */
        fun seal(plaintext: ByteArray, associatedData: ByteArray): ByteArray =
            cipher.encryptBlocking(plaintext, associatedData)

        /** The plaintext, or `null` if [box] was not sealed under this key with [associatedData]. */
        fun open(box: ByteArray, associatedData: ByteArray): ByteArray? =
            runCatching { cipher.decryptBlocking(box, associatedData) }.getOrNull()
    }
}
