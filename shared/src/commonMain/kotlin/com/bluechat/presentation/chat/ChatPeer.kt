package com.bluechat.presentation.chat

import com.bluechat.domain.repository.BlePeripheralServer
import com.bluechat.domain.repository.PeerDirectory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.runningFold
import kotlinx.coroutines.flow.stateIn

/**
 * Who a chat screen is about, worked out from the argument its route carries.
 *
 * A chat route carries a conversation id, which is the peer's stable identity as soon as one
 * is known -- and a transport address only when the chat was opened straight from the device
 * picker or the server's client list, before anyone has announced themselves. An address is
 * not a peer: it rotates on every radio cycle, and a screen that keeps comparing it against
 * live state loses its conversation, its title and its connection state the moment it changes.
 * That is the shape of defects #19, #26 and #27, which were three bugs only because there were
 * three chat screens, each with its own idea of who it was talking to.
 *
 * Two sources, in this order of authority:
 *  - the server's connected client list, which carries each link's **proven** identity and is
 *    right the instant the link is admitted;
 *  - [PeerDirectory.observeConversationKey], which covers a peer that is not connected to us
 *    at all, and lags a live link by one database write.
 *
 * Once either has answered, the answer sticks. Neither source can find a peer by an address it
 * has already left, so letting a resolved id fall back to the route's argument would put the
 * screen straight back where it started.
 */
class ChatPeer(
    private val server: BlePeripheralServer,
    private val peerDirectory: PeerDirectory,
) {

    /**
     * Hot, and started eagerly with [scope]: `first()` on a cold fold hands back its seed --
     * the route's address -- so a message sent the instant a screen opened went out addressed
     * to the link rather than to the peer (defect #27).
     */
    fun observe(transportId: String, scope: CoroutineScope): StateFlow<String> = combine(
        server.connectedClients,
        peerDirectory.observeConversationKey(transportId),
    ) { clients, key ->
        clients.firstOrNull { it.identifier == transportId }?.peerId
            // The directory hands back the address itself until it knows better; that is not
            // an answer, and taking it as one would overwrite an id we had already resolved.
            ?: key.takeIf { it != transportId }
    }
        .runningFold(transportId) { known, found -> found ?: known }
        .distinctUntilChanged()
        .stateIn(scope, SharingStarted.Eagerly, transportId)

    /**
     * This screen's peer, read now rather than awaited: a flow is the wrong tool for a send,
     * which cannot wait for an emission and must not fall back to the address.
     *
     * [known] is what [observe] has settled on, and is the only source that still knows who a
     * conversation is with once the address it was opened under has rotated away.
     */
    suspend fun now(transportId: String, known: String): String =
        server.connectedClients.value.firstOrNull { it.identifier == transportId }?.peerId
            // observeContact, not contactFor: the latter looks a peer up by id alone, and the
            // argument here is an address whenever the screen was opened from the picker. It
            // quietly answered null for exactly the case this fallback exists to cover.
            ?: peerDirectory.observeContact(transportId).first()?.contactId
            ?: known
}
