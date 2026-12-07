package com.bluechat.presentation.chat

import com.bluechat.data.identity.PeerIds
import com.bluechat.domain.repository.PeerDirectory
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/** What the chat's top bar says about who is at the other end (M3). */
enum class PeerIdentity {
    /** The peer proved it holds its key. */
    Verified,

    /** A build before M3: let in until F0, but it cannot prove who it is (D4). */
    Unverified,
}

/**
 * The identity of whoever [transportId] belongs to, as the contact list has it: a contact
 * whose id is a key got in only through a signed handshake, so it is verified; a known peer
 * with any other id is a build before M3. `null` while nobody has announced themselves yet
 * (the chat was opened straight from the picker), which says nothing either way.
 */
fun PeerDirectory.observePeerIdentity(transportId: String): Flow<PeerIdentity?> =
    observeConversationKey(transportId)
        .map { key ->
            when {
                PeerIds.isKey(key) -> PeerIdentity.Verified
                contactFor(key) != null -> PeerIdentity.Unverified
                else -> null
            }
        }
        .distinctUntilChanged()
