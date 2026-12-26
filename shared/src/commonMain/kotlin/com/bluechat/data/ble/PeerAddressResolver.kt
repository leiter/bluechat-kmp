package com.bluechat.data.ble

import com.bluechat.domain.model.BleDevice

/**
 * Which address to dial for a peer we want back.
 *
 * A BLE random address rotates whenever the peer's radio cycles, and an *established*
 * connection keeps the address it was made with, so three addresses for one peer can be in
 * play at once: the one we are connected on, the one the peer advertises now, and whatever a
 * stale scan result still offers. Dialling the stale one fails with `Disconnect detected`
 * after a 30 s timeout per attempt, while the peer sits there advertising healthily and the
 * server never sees the attempt at all (device session 2026-12-26).
 *
 * So an address is only worth dialling while the peer is *still advertising it*. When it is
 * not, M1's advertised name is the one thing we can match before connecting -- the peer id
 * (M3) only arrives in the profile, once a link is already up.
 *
 * **The name is a hint, not a key.** It is at most 12 bytes, the user chooses it, and two
 * people may share one. That is tolerable here because it only ever picks which address to
 * *try*: the handshake still decides who we are talking to, conversations are keyed on the
 * peer id rather than on an address, and connecting to the wrong person shows up as being
 * connected to that person, not as their messages landing in someone else's chat. Redirecting
 * needs positive evidence; with none, [resolve] hands back the address it was given and lets
 * the radio have the last word.
 */
internal object PeerAddressResolver {

    /** One address seen advertising, and what it called itself (M1). */
    data class Seen(val address: String, val advertisedName: String?, val seenAt: Long)

    /**
     * The address to dial for [wanted], given everything [seen] advertising and the name
     * [wanted] went by when we last saw it.
     *
     * In order: [wanted] itself while it is still advertising; else the freshest other address
     * advertising the same name; else [wanted] unchanged, because no evidence is not evidence
     * of absence -- the app may simply not have scanned yet.
     */
    fun resolve(
        wanted: String,
        advertisedName: String?,
        seen: Collection<Seen>,
        now: Long,
    ): String {
        val fresh = seen.filter { now - it.seenAt <= BleDevice.NEARBY_WINDOW_MILLIS }
        if (fresh.any { it.address == wanted }) return wanted
        if (advertisedName.isNullOrBlank()) return wanted
        return fresh
            .filter { it.address != wanted && it.advertisedName == advertisedName }
            .maxByOrNull { it.seenAt }
            ?.address
            ?: wanted
    }
}
