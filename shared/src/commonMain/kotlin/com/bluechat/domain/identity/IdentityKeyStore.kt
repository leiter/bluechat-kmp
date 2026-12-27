package com.bluechat.domain.identity

/**
 * Where the platform keeps this install's private key (M3, design §5.3).
 *
 * Android: encrypted under an AES key that lives in the Android Keystore, because the Keystore
 * cannot hold an Ed25519 key below API 33. iOS: the Keychain, this device only, so an iCloud
 * backup does not carry the identity to another phone. Moving an identity is deliberate (§6).
 */
interface IdentityKeyStore {
    /** The stored private key (32 bytes), or `null` on first launch. */
    fun load(): ByteArray?

    fun save(privateKey: ByteArray)

    /**
     * Forgets the key, so the next [load] behaves like a first launch (design §6.3).
     *
     * Only "Remove this identity from this phone" calls this. The key is not recoverable
     * afterwards except from an export file.
     */
    fun clear()
}
