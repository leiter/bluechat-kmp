package com.bluechat.domain.model

/**
 * A client currently connected to our GATT server.
 *
 * [identifier] is the link: the Bluetooth address or CoreBluetooth UUID this client is reached
 * at *right now*. It rotates -- a client that drops and comes back is the same person at a new
 * address -- so it identifies the connection, never the peer.
 *
 * [peerId] is who they are: the stable identity their `Profile` announced, which is what the
 * rest of the app keys on. `null` until the handshake admits them, because before that we have
 * a link to somebody we cannot name yet. A screen comparing [identifier] to a remembered
 * address instead of comparing [peerId] is the shape of defects #26 and #27: it loses the peer
 * the moment their address changes.
 */
data class ConnectedClient(
    val identifier: String,
    val name: String?,
    val peerId: String? = null,
)
