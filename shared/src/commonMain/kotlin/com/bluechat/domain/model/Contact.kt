package com.bluechat.domain.model

/**
 * Someone we have met, identified by [contactId] -- the stable id they announced, not the
 * address we reached them at.
 *
 * Replaces `FavoriteDevice`, which was keyed on the Bluetooth address and so could not survive
 * address randomisation.
 */
data class Contact(
    val contactId: String,
    val announcedName: String?,
    val nickname: String?,
    val lastTransportId: String,
    /**
     * Which BLE role last reached this peer: true when it is a client of ours, so a reply has
     * to go out through the peripheral role. Null for a peer never connected to.
     *
     * Recorded rather than inferred. The live client list is right only while the peer is
     * connected, and a chat has to be able to reach a client of ours that has stepped away
     * (defect #19).
     */
    val reachedAsServer: Boolean? = null,
    val firstSeenAt: Long,
    val lastSeenAt: Long,
    val isFavourite: Boolean = false,
    val isBlocked: Boolean = false,
    /** What this peer's build can receive (M1); `null` until it has sent a profile. */
    val protocol: PeerProtocol? = null,
    /**
     * M3: what two people compare to be sure this is the right key, e.g. `3F7A 91C2 0B4E 77D1
     * A0C3`. `null` for a peer on a build before M3, whose id is not a key.
     */
    val fingerprint: String? = null,
) {
    /**
     * Whether this peer proved it holds its key (M3). A contact's id is its key, and a key id
     * only gets in through a signed handshake, so this follows from the id. `false` for a
     * build before M3, let in until F0 and shown as "unverified" (D4).
     */
    val isVerified: Boolean get() = fingerprint != null

    /**
     * Whether a message needing [capability] may be sent to this peer. `false` for a peer that
     * never sent a profile: when in doubt, fall back.
     */
    fun supports(capability: String): Boolean = protocol?.supports(capability) == true

    /**
     * What to show. Derived rather than stored, so there is no third copy to fall out of sync.
     *
     * Our own nickname beats the name the peer claims, which is the rule B4 depends on: once
     * profile exchange starts filling [announcedName] over the air, a local rename must not be
     * overwritten by whatever the other side says it is called.
     *
     * The fallback is a truncated id -- ugly on purpose. A contact with no name at all means we
     * received an identity but never a profile, and that should look like missing data rather
     * than like a device called "Unknown".
     */
    val displayName: String
        get() = nickname?.takeIf { it.isNotBlank() }
            ?: announcedName?.takeIf { it.isNotBlank() }
            ?: contactId.take(SHORT_ID_LENGTH)

    /** True once we have a name from either side; drives "needs a name" affordances in B3. */
    val isNamed: Boolean
        get() = !nickname.isNullOrBlank() || !announcedName.isNullOrBlank()

    companion object {
        const val SHORT_ID_LENGTH = 8
    }
}
