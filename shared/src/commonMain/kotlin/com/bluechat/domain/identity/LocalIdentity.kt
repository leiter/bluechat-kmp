package com.bluechat.domain.identity

/**
 * Who this install is (M3): an Ed25519 key pair, created on first launch and kept for the life
 * of the app data. See `doc/design-identity-conversations.md` §5.
 *
 * [peerId] *is* the public key (D2), so a stored peer id pins the key: nobody can take over a
 * contact by announcing its id, because they cannot sign for it.
 */
interface LocalIdentity {
    /** The public key, base64url without padding: 43 characters. */
    val peerId: String

    /** What a contact compares against: see `Contact.fingerprint`. */
    val fingerprint: String

    /** An Ed25519 signature (64 bytes) over [message]. */
    fun sign(message: ByteArray): ByteArray
}
