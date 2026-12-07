package com.bluechat.data.identity

import dev.whyoleg.cryptography.CryptographyProvider
import dev.whyoleg.cryptography.algorithms.EdDSA
import dev.whyoleg.cryptography.algorithms.SHA256

/**
 * The few Ed25519 operations the app needs, over raw 32-byte keys, so nothing else touches the
 * crypto library. The provider is BouncyCastle on Android (the platform has Ed25519 only from
 * API 33) and CryptoKit on iOS.
 */
internal object Ed25519 {
    const val KEY_BYTES = 32
    const val SIGNATURE_BYTES = 64

    private val provider get() = CryptographyProvider.Default
    private val eddsa get() = provider.get(EdDSA)

    /** A new private key, raw (32 bytes). */
    fun generatePrivateKey(): ByteArray =
        eddsa.keyPairGenerator(EdDSA.Curve.Ed25519).generateKeyBlocking()
            .privateKey.encodeToByteArrayBlocking(EdDSA.PrivateKey.Format.RAW)

    fun publicKeyOf(privateKey: ByteArray): ByteArray =
        decodePrivate(privateKey).getPublicKeyBlocking().encodeToByteArrayBlocking(EdDSA.PublicKey.Format.RAW)

    fun sign(privateKey: ByteArray, message: ByteArray): ByteArray =
        decodePrivate(privateKey).signatureGenerator().generateSignatureBlocking(message)

    /** Whether [signature] is [publicKey]'s over [message]. Malformed input is `false`, never a throw. */
    fun verify(publicKey: ByteArray, message: ByteArray, signature: ByteArray): Boolean {
        if (publicKey.size != KEY_BYTES || signature.size != SIGNATURE_BYTES) return false
        return runCatching {
            eddsa.publicKeyDecoder(EdDSA.Curve.Ed25519)
                .decodeFromByteArrayBlocking(EdDSA.PublicKey.Format.RAW, publicKey)
                .signatureVerifier()
                .tryVerifySignatureBlocking(message, signature)
        }.getOrDefault(false)
    }

    fun sha256(bytes: ByteArray): ByteArray = provider.get(SHA256).hasher().hashBlocking(bytes)

    private fun decodePrivate(privateKey: ByteArray): EdDSA.PrivateKey {
        require(privateKey.size == KEY_BYTES) { "An Ed25519 private key is $KEY_BYTES bytes" }
        return eddsa.privateKeyDecoder(EdDSA.Curve.Ed25519)
            .decodeFromByteArrayBlocking(EdDSA.PrivateKey.Format.RAW, privateKey)
    }
}
