package com.bluechat.data.ble

import com.bluechat.data.ble.PeerAddressResolver.Seen
import com.bluechat.domain.model.BleDevice
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Picking which address to dial for a peer whose random address has rotated (device session
 * 2026-12-26): three addresses for one peer were in play at once, and the app dialled the dead
 * one three times over 90 s while the peer advertised healthily at another.
 */
class PeerAddressResolverTest {

    private val now = 1_000_000L
    private val old = now - BleDevice.NEARBY_WINDOW_MILLIS - 1
    private val wanted = "AA:BB:CC:DD:EE:01"
    private val rotated = "11:22:33:44:55:66"

    @Test
    fun `an address still advertising is the one to dial`() {
        val seen = listOf(Seen(wanted, "Pixel2", now), Seen(rotated, "Pixel2", now))
        assertEquals(wanted, PeerAddressResolver.resolve(wanted, "Pixel2", seen, now))
    }

    @Test
    fun `a rotated address is followed by name - device session 2026-12-26`() {
        // Exactly the device case: the wanted address went quiet, the same peer is advertising
        // the same name somewhere else.
        val seen = listOf(Seen(wanted, "Pixel2", old), Seen(rotated, "Pixel2", now))
        assertEquals(rotated, PeerAddressResolver.resolve(wanted, "Pixel2", seen, now))
    }

    @Test
    fun `the freshest of several namesakes wins`() {
        val seen = listOf(
            Seen(wanted, "Pixel2", old),
            Seen("01:01:01:01:01:01", "Pixel2", now - 5_000),
            Seen(rotated, "Pixel2", now - 1_000),
        )
        assertEquals(rotated, PeerAddressResolver.resolve(wanted, "Pixel2", seen, now))
    }

    @Test
    fun `another name is never followed`() {
        val seen = listOf(Seen(wanted, "Pixel2", old), Seen(rotated, "SevenB", now))
        assertEquals(wanted, PeerAddressResolver.resolve(wanted, "Pixel2", seen, now))
    }

    @Test
    fun `a stale namesake is no better than the address we have`() {
        val seen = listOf(Seen(wanted, "Pixel2", old), Seen(rotated, "Pixel2", old))
        assertEquals(wanted, PeerAddressResolver.resolve(wanted, "Pixel2", seen, now))
    }

    /**
     * No sighting is not evidence of absence -- the app may simply not have scanned yet, which
     * is the state after every launch, since the cache is in memory.
     */
    @Test
    fun `with nothing seen the address is handed back unchanged`() {
        assertEquals(wanted, PeerAddressResolver.resolve(wanted, "Pixel2", emptyList(), now))
        assertEquals(wanted, PeerAddressResolver.resolve(wanted, null, emptyList(), now))
    }

    /** A peer with no M1 name cannot be followed; guessing by anything else would be worse. */
    @Test
    fun `an unnamed peer is not followed`() {
        val seen = listOf(Seen(wanted, null, old), Seen(rotated, null, now))
        assertEquals(wanted, PeerAddressResolver.resolve(wanted, null, seen, now))
        assertEquals(wanted, PeerAddressResolver.resolve(wanted, "", seen, now))
    }
}
