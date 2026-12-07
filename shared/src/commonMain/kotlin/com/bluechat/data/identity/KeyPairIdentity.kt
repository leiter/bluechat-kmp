package com.bluechat.data.identity

import com.bluechat.data.ble.bleLog
import com.bluechat.domain.identity.IdentityKeyStore
import com.bluechat.domain.identity.LocalIdentity

/** A [LocalIdentity] over a raw Ed25519 private key. */
class KeyPairIdentity(private val privateKey: ByteArray) : LocalIdentity {
    override val peerId: String = PeerIds.fromPublicKey(Ed25519.publicKeyOf(privateKey))

    override val fingerprint: String = requireNotNull(PeerIds.fingerprint(peerId))

    override fun sign(message: ByteArray): ByteArray = Ed25519.sign(privateKey, message)

    companion object {
        /**
         * This install's identity: the stored key, or a new one, saved before it is used.
         *
         * A stored key that cannot be read (Android: its blob restored onto another phone,
         * whose Keystore lacks the wrapping key) is replaced by a new identity. It is lost
         * either way, and a new phone should get a new identity; peers see a new contact.
         */
        fun loadOrCreate(store: IdentityKeyStore): KeyPairIdentity {
            val stored = runCatching { store.load() }
                .onFailure { bleLog("Identity", "stored key unreadable, starting a new identity: ${it.message}") }
                .getOrNull()
                ?.takeIf { it.size == Ed25519.KEY_BYTES }
            val key = stored ?: Ed25519.generatePrivateKey().also(store::save)
            return KeyPairIdentity(key)
        }

        /** A throwaway identity (tests, simulated peers). */
        fun generate(): KeyPairIdentity = KeyPairIdentity(Ed25519.generatePrivateKey())
    }
}
