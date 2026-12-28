package com.bluechat.domain.repository

import com.bluechat.domain.interaction.InteractionDraft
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

    /**
     * Sends to every connected client. [messageId] is carried on the wire for de-duplication.
     *
     * @return how many clients received the whole message. 0 means it reached nobody, which
     *   the caller must not show as Sent. A client that fails part-way is reported through
     *   [lastError] and skipped; it is not an error for the rest.
     */
    suspend fun sendToAll(messageId: String, body: String): Int

    /**
     * Sends to one client, addressed by **who it is**, not by the address it is reached at.
     *
     * The server holds the mapping, because it is the only part of the app that learns a
     * link's identity at the moment the link comes up. A caller passing an address instead
     * could name one the peer had already left -- the mistake behind defects #26 and #27.
     *
     * @throws IllegalStateException if that peer is not connected, so the caller can mark
     *   the message Failed. It used to return quietly, and the message showed as Sent although
     *   nothing went out. (Read receipts, by contrast, stay best effort.)
     */
    suspend fun sendTo(peerId: String, messageId: String, body: String, conversationId: String? = null)

    /**
     * Tells one client we have read its message [messageId] (C3). Best effort: does nothing
     * if that peer is no longer connected. Addressed by identity, as [sendTo].
     */
    /**
     * M4 §4.4: sends one message to every member of a group **this phone hosts**, and keeps it
     * for the members that are away (D3).
     *
     * Separate from [sendToAll], which goes to whoever is connected and carries no conversation
     * id: this is addressed to a group's membership, which is not the same set. Members that are
     * not connected are not an error -- they are what the backlog is for.
     *
     * @return how many members it reached now.
     */
    suspend fun sendToGroup(conversationId: String, messageId: String, body: String): Int

    /**
     * M4 §4.5: tells [peerId] it is in a group we host. Best effort, as everything addressed
     * to one client is: a peer that misses it is told again next time it connects.
     */
    /**
     * M4 §4.4 step 4: tells an author how many members have read one of its group messages.
     * Best effort -- an author that is away is not told at the time, and is brought up to date
     * on its next connection (`IncomingMessageCoordinator.resendGroupReadCounts`).
     */
    suspend fun sendGroupRead(
        peerId: String,
        conversationId: String,
        messageId: String,
        readers: Int,
        members: Int,
    )

    /** M4 §4.3: tells [peerId] what a topic of ours it is in is called. */
    /**
     * M6 §7: one interaction event to every member of a group we host, kept for whoever is
     * away, exactly as a message is. Returns how many links took it.
     */
    suspend fun sendInteractionToGroup(draft: InteractionDraft): Int

    /** M6 §7: one interaction event to a single peer, for a topic or a direct chat. */
    suspend fun sendInteractionTo(peerId: String, draft: InteractionDraft)

    suspend fun sendConversationUpdate(peerId: String, conversationId: String, title: String?)

    suspend fun sendGroupInvite(peerId: String, conversationId: String, title: String?, members: List<String>)

    /**
     * M6: tells every remaining member of a group **we host** that [memberId] has left.
     *
     * Not sent to the leaver: they know, and their copy is already marked. Skipped for a member
     * whose build lacks `groups.leave`, which keeps a stale membership list -- harmless, because
     * the host has stopped relaying the leaver either way.
     */
    suspend fun announceDeparture(conversationId: String, memberId: String)

    suspend fun sendReadReceipt(peerId: String, messageId: String, conversationId: String? = null)

    fun release()
}
