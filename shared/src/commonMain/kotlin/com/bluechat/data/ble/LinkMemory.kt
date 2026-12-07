package com.bluechat.data.ble

import kotlinx.serialization.Serializable

/**
 * Who the server's clients turned out to be, kept where it survives the process (iOS state
 * restoration).
 *
 * When iOS terminates the app in the background, CoreBluetooth keeps its connections and
 * relaunches the app for the next write. The clients' links are still up and their handshake
 * is long done, so they will not send another Hello, but a new process has forgotten them, and
 * its gates would refuse the very write that woke it as "before the handshake". With this, the
 * server resumes those links instead (`PeripheralServerCore.resumeClients`).
 *
 * Only Android has no use for it: Android does not relaunch a server process for a write.
 */
internal interface LinkMemory {
    fun remember(transportId: String, link: RememberedLink)
    fun forget(transportId: String)
    fun forgetAll()
    fun recall(): Map<String, RememberedLink>
}

/** A link whose handshake finished: who is at the other end, and what we called it. */
@Serializable
internal data class RememberedLink(
    val peerId: String,
    val verified: Boolean,
    val name: String? = null,
    /**
     * F1: the sealed link's keys, or `null` for an unsealed one. Without them the relaunched
     * process could not open the write that woke it. Forgotten with the link.
     */
    val session: RememberedSession? = null,
)

/** See `LinkSession.export`: both directions' keys (base64url) and the relaunch epoch. */
@Serializable
internal data class RememberedSession(
    val sendKey: String,
    val receiveKey: String,
    val epoch: Int,
)
