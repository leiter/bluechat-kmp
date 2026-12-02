package com.bluechat.domain.repository

import com.bluechat.domain.model.ConnectedClient
import com.bluechat.domain.model.PeerMessage
import com.bluechat.domain.model.ServerState
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

interface BlePeripheralServer {
    val serverState: StateFlow<ServerState>
    val connectedClients: StateFlow<List<ConnectedClient>>

    /** Decoded messages from connected clients. */
    val incomingMessages: Flow<PeerMessage>

    /** Human-readable reason the server could not start, or `null` if there is none. */
    val lastError: StateFlow<String?>

    fun startAdvertising()
    fun stopAdvertising()

    /** Sends to every connected client. [messageId] is carried on the wire for de-duplication. */
    suspend fun sendToAll(messageId: String, body: String)

    /**
     * Sends to one client, addressed by its transport id.
     *
     * @throws IllegalStateException if that client is not connected, so the caller can mark
     *   the message Failed. It used to return quietly, and the message showed as Sent although
     *   nothing went out. (Read receipts, by contrast, stay best effort.)
     */
    suspend fun sendTo(transportId: String, messageId: String, body: String)

    /**
     * Tells one client we have read its message [messageId] (C3). Best effort: does nothing
     * if that client is no longer connected.
     */
    suspend fun sendReadReceipt(transportId: String, messageId: String)

    fun release()
}
