package com.bluechat.domain.repository

import com.bluechat.domain.model.Contact
import com.bluechat.domain.model.PeerProtocol
import kotlinx.coroutines.flow.Flow

/**
 * Translates between how we *reach* a peer and who that peer *is*.
 *
 * Conversations are keyed on the stable peer id. Until a peer announces itself we only have
 * its transport address, so [observeConversationKey] starts with that address and switches to
 * the real identity the moment it is known -- at which point the chat screen is already open
 * and simply follows along.
 */
interface PeerDirectory {

    /**
     * Records that [peerId] is currently reachable at [transportId], in the role given by
     * [reachedAsServer]: `true` when the packet came up through our GATT server, so this peer
     * is a client of ours and a reply has to go out through the peripheral role.
     *
     * The role is stored rather than inferred later. Both sides announce themselves as soon as
     * a connection comes up, so this runs on every connection, and the chat list can tell how
     * to reach a peer even while nobody is connected -- which is exactly when guessing from the
     * live client list sent the user to a screen that could not send (defect #19).
     *
     * [displayName] is `null` when the caller has no name to offer (a chat message, say, as
     * opposed to an identity announcement). In that case any previously announced name is
     * kept rather than overwritten.
     */
    suspend fun remember(
        peerId: String,
        transportId: String,
        reachedAsServer: Boolean,
        displayName: String? = null,
    )

    /**
     * Records what [peerId]'s build can receive, from its profile (M1). Called after
     * [remember], so the contact exists. Every profile replaces what was there: a peer that
     * went back to an older build must not keep the capabilities of the newer one.
     */
    suspend fun recordProtocol(peerId: String, protocol: PeerProtocol)

    /**
     * The conversation key to use for the peer currently reachable at [transportId]: its stable
     * peer id once known, otherwise [transportId] itself.
     */
    fun observeConversationKey(transportId: String): Flow<String>

    /** Display name a peer announced, if we have ever heard from it. */
    fun observeDisplayName(transportId: String): Flow<String?>

    /**
     * Display name for a known peer id, or `null` if we have never heard from it.
     *
     * This is the *resolved* name: a local nickname wins over whatever the peer announced.
     */
    suspend fun nameOf(peerId: String): String?

    /**
     * The full contact record for a known peer id, or `null` if we have never heard from it.
     *
     * The message path needs more than a name -- it has to know whether the sender is blocked
     * before it stores or notifies.
     */
    suspend fun contactFor(peerId: String): Contact?

    /**
     * [id]'s contact as it changes, where [id] is a peer id or a transport address.
     *
     * A one-shot [contactFor] is not enough for anything that has to keep following the peer:
     * its address changes under us when the peer's BLE address rotates and we reach it again,
     * and a screen holding the address it read once would be left comparing against an address
     * nobody has any more.
     */
    fun observeContact(id: String): Flow<Contact?>
}
