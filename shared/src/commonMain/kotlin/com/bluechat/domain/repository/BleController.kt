package com.bluechat.domain.repository

import com.bluechat.domain.interaction.InteractionDraft
import com.bluechat.domain.model.BleDevice
import com.bluechat.domain.model.ConnectionState
import com.bluechat.domain.model.PeerMessage
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

interface BleController {
    val scannedDevices: StateFlow<List<BleDevice>>
    val connectionState: StateFlow<ConnectionState>

    /** Transport address of the peripheral we are currently connected (or connecting) to. */
    val connectedDeviceId: StateFlow<String?>

    /** Decoded messages from the connected peripheral. */
    val incomingMessages: Flow<PeerMessage>

    /** How many reconnect attempts have been made for the current drop; 0 when connected. */
    val reconnectAttempt: StateFlow<Int>

    companion object {
        /**
         * How many times a dropped link is retried before the client gives up, and the number
         * the chat's "attempt 2 of 5" banner counts towards.
         *
         * It lives here because both the controller that enforces it and the screen that
         * reports it need it, and they used to hold separate copies kept equal by a comment
         * ("Matches the controller's limit"). Nothing made that true, so the banner could have
         * counted towards a limit the controller had stopped using.
         */
        const val MAX_RECONNECT_ATTEMPTS = 5
    }

    /** Signal strength of the live connection, or `null` when it is not known. */
    val rssi: StateFlow<Int?>

    /**
     * Last scan/connect failure, or `null` if there is nothing to report. Errors are surfaced
     * here rather than thrown away so the UI can tell the user why nothing is happening.
     */
    val lastError: StateFlow<String?>

    /**
     * Starts or stops the device picker's scan. Shorthand for [setScanHold] with the picker as
     * holder; starting also clears [lastError].
     */
    fun startScan()
    fun stopScan()

    /**
     * Keeps the shared scan running while at least one holder wants it (B5).
     *
     * Several parts of the app need scan results at once: the device picker, auto-reconnect
     * looking for a lost peer, and the chat list and contacts screens showing who is nearby.
     * Each holds the scan under its own [holder] name and releases only its own hold, so one
     * of them stopping can no longer kill another's scan.
     */
    fun setScanHold(holder: String, active: Boolean)
    fun clearError()
    /**
     * Opens a link to [deviceId].
     *
     * [advertisedName] is who we are looking for, when the caller knows: a BLE random address
     * rotates, so a stored one may belong to nobody, and the name a peer advertises (M1) is
     * the only stable thing about it that is visible before a link exists. Given one, an
     * implementation may dial a *different* address that is advertising that name instead. It
     * is a hint for finding the peer, never a claim about who answered -- the handshake still
     * decides that.
     */
    suspend fun connect(deviceId: String, advertisedName: String? = null)
    suspend fun disconnect()

    /** Disconnects and suppresses auto-reconnect, for when the user asked to leave. */
    fun disconnectIntentionally()

    fun enableAutoReconnect(enabled: Boolean)

    /**
     * Sends a chat message. [messageId] is carried on the wire so the peer can de-duplicate.
     * [conversationId] names a topic or group (M2); `null`, the direct chat, is what every
     * build understands. Only send one to a peer whose contact `supports("conversations")`.
     */
    suspend fun send(messageId: String, body: String, conversationId: String? = null)

    /** Tells the peer we have read their message [messageId]. */
    suspend fun sendReadReceipt(messageId: String, conversationId: String? = null)

    /** Transient typing signal. Best-effort: failures are not worth reporting. */
    suspend fun sendTypingIndicator(isTyping: Boolean)

    /**
     * M4 (D3): asks this link's peer, as the host of [conversationId], for every group message
     * newer than [since] -- the author's clock on the newest one we already have, or 0 for none.
     *
     * Best effort, like a read receipt: a group catches up on the next connection anyway, so a
     * link that has gone is not worth reporting here.
     */
    /**
     * M4 §4.3: tells the peer we are connected to what a topic of ours is called.
     *
     * The client half as well as the server's, because a topic can be owned by either side --
     * unlike a group, whose host is always the phone in Server Mode.
     */
    suspend fun sendConversationUpdate(conversationId: String, title: String?)

    /**
     * M6 §7: one interaction event to the server we are connected to -- the host, when the
     * conversation is a group it hosts, which is who relays it on. `false` if it could not go.
     */
    suspend fun sendInteraction(draft: InteractionDraft): Boolean

    /** M6: tells this link's peer -- our host -- that we have left [conversationId]. */
    suspend fun sendGroupLeave(conversationId: String, memberId: String): Boolean

    suspend fun sendGroupSync(conversationId: String, since: Long)

    fun release()
}
