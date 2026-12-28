package com.bluechat.data.backup

import dev.whyoleg.cryptography.BinarySize.Companion.bytes
import dev.whyoleg.cryptography.CryptographyProvider
import dev.whyoleg.cryptography.algorithms.ChaCha20Poly1305
import dev.whyoleg.cryptography.algorithms.PBKDF2
import dev.whyoleg.cryptography.algorithms.SHA512

/**
 * The crypto behind an export file (M5, design §6.2): a passphrase stretched into a key, and
 * ChaCha20-Poly1305 over the body.
 *
 * The design asked for Argon2id and XChaCha20-Poly1305. Neither is available on both
 * platforms: `cryptography-kotlin` 0.6.0 offers PBKDF2, HKDF and ChaCha20-Poly1305, and
 * CryptoKit has no Argon2id at all, so no JVM-side provider could fix iOS. PBKDF2 resists
 * custom hardware less well than Argon2id, which is the real cost of this; a hand-rolled or
 * thinly-maintained Argon2id guarding a private key was judged the worse trade (decision M5-1).
 * The KDF is named in the file's header, so a later format can move without breaking old files.
 *
 * On iOS the PBKDF2 comes from CommonCrypto (`cryptography-provider-apple`), because the
 * CryptoKit provider has none: without that dependency every export and import there fails
 * with "Algorithm not found". `BackupCryptoTest` holds both platforms to the same vectors.
 *
 * The nonce is not our problem: ChaCha20-Poly1305's 96-bit nonce is risky only when one key
 * encrypts many messages, and here a freshly salted key encrypts exactly one body.
 */
internal object BackupCrypto {
    /** Named in the header, so a reader knows what it is being asked to do. */
    const val KDF_NAME = "PBKDF2-HMAC-SHA512"

    /** OWASP's 2023 figure for PBKDF2-HMAC-SHA512. Written into the file, so it can rise. */
    const val DEFAULT_ITERATIONS = 210_000

    const val SALT_BYTES = 16
    private const val KEY_BYTES = 32

    private val provider get() = CryptographyProvider.Default

    /**
     * The file's key, from [passphrase] and the header's [salt].
     *
     * Blocking, and slow on purpose -- that is what [iterations] buys. Callers run it off the
     * main thread; on an old phone it takes seconds.
     */
    fun deriveKey(passphrase: String, salt: ByteArray, iterations: Int): ByteArray =
        provider.get(PBKDF2)
            .secretDerivation(SHA512, iterations, KEY_BYTES.bytes, salt)
            .deriveSecretToByteArrayBlocking(passphrase.encodeToByteArray())

    /** [plaintext] sealed under [key], with [associatedData] -- the header -- authenticated too. */
    fun seal(key: ByteArray, plaintext: ByteArray, associatedData: ByteArray): ByteArray =
        cipher(key).encryptBlocking(plaintext, associatedData)

    /**
     * The body, or `null`: a wrong passphrase and a tampered header are the same answer here,
     * because both mean the tag does not verify.
     */
    fun open(key: ByteArray, box: ByteArray, associatedData: ByteArray): ByteArray? =
        runCatching { cipher(key).decryptBlocking(box, associatedData) }.getOrNull()

    private fun cipher(key: ByteArray) = provider.get(ChaCha20Poly1305).keyDecoder()
        .decodeFromByteArrayBlocking(ChaCha20Poly1305.Key.Format.RAW, key)
        .cipher()
}
