package com.bluechat.data.ble

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** M1: the display name in a server's scan response. */
class AdvertisedNameTest {

    @Test
    fun `a short name round trips`() {
        assertEquals("Marco", AdvertisedName.decode(AdvertisedName.encode("Marco")))
    }

    @Test
    fun `a long name is cut to fit the scan response`() {
        val payload = AdvertisedName.encode("Marco's Pixel 7a in the kitchen")
        // Service data header (2) + 128-bit UUID (16) + payload must fit 31 bytes.
        assertTrue(2 + 16 + payload.size <= 31, "payload is ${payload.size} bytes")
        assertEquals("Marco's Pixe", AdvertisedName.decode(payload))
    }

    @Test
    fun `the cut never splits a character`() {
        // "ö" is 2 bytes and "🙂" 4, so a byte-wise cut at 12 would land inside one of them.
        listOf("Jürgen Sößmann", "ööööööö", "Ana 🙂🙂🙂", "日本語の名前です").forEach { name ->
            val decoded = AdvertisedName.decode(AdvertisedName.encode(name))!!
            assertTrue(name.startsWith(decoded), "'$decoded' is not a prefix of '$name'")
            assertTrue('�' !in decoded, "'$decoded' contains a broken character")
        }
    }

    @Test
    fun `names are trimmed and a blank name advertises nothing`() {
        assertEquals("Bob", AdvertisedName.decode(AdvertisedName.encode("  Bob  ")))
        assertNull(AdvertisedName.decode(AdvertisedName.encode("   ")))
    }

    @Test
    fun `payloads that are not ours are ignored`() {
        assertNull(AdvertisedName.decode(null))
        assertNull(AdvertisedName.decode(byteArrayOf()))
        // A later format this build does not know.
        assertNull(AdvertisedName.decode(byteArrayOf(2) + "Bob".encodeToByteArray()))
    }
}
