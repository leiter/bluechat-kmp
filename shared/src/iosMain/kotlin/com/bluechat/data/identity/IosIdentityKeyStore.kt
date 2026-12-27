package com.bluechat.data.identity

import com.bluechat.domain.identity.IdentityKeyStore

/**
 * Keeps the identity's private key in the Keychain (design §5.3), readable after the first
 * unlock -- the app runs Bluetooth in the background -- and **this device only**, so an iCloud
 * backup does not carry the identity to another phone. Moving an identity is §6's job.
 *
 * A Keychain item outlives the app: reinstalling keeps the identity, although the database
 * (and so every contact) is gone.
 */
class IosIdentityKeyStore : IdentityKeyStore {
    private val item = KeychainItem(service = "com.bluechat.identity", account = "ed25519")

    override fun load(): ByteArray? = item.load()

    override fun save(privateKey: ByteArray) = item.save(privateKey)

    override fun clear() = item.delete()
}
