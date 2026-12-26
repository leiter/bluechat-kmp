package com.bluechat.data.ble

import com.bluechat.data.ble.KableCentralController.Companion.DEFAULT_MAX_FRAME_SIZE
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * [frameSizeFrom] is the whole of defect #18: the link used to be framed from whichever of
 * the two sources was read, and one of them can momentarily read as "nothing".
 */
class MtuNegotiationTest {

    @Test
    fun `uses the negotiated MTU less the ATT header - capped at the ATT value limit`() {
        // 517 - 3 is 514, but an attribute may hold only 512 octets.
        assertEquals(MAX_ATT_VALUE_SIZE, frameSizeFrom(negotiatedMtu = 517, reportedMax = 514))
        assertEquals(400, frameSizeFrom(negotiatedMtu = 403, reportedMax = 400))
    }

    @Test
    fun `a full frame never exceeds what an attribute may hold - device session 2026-12-26`() {
        // Framing at 514 made every message long enough to need a second frame fail: the
        // first frame filled to 514 was rejected by the stack, so nothing reached the peer
        // and the send threw rather than timing out. Anything past ~125 characters.
        for (mtu in listOf(517, 600, 1024)) {
            val size = frameSizeFrom(negotiatedMtu = mtu, reportedMax = mtu - ATT_HEADER_SIZE)
            assertTrue(size <= MAX_ATT_VALUE_SIZE, "frame of $size from MTU $mtu is over the limit")
        }
    }

    @Test
    fun `defect 18 - a negotiated MTU survives kable not having stored it yet`() {
        // The race: requestMtu returned 517, and the state behind maximumWriteValueLengthForType
        // has not been written, so it still answers with the 23-byte default's 20 bytes.
        assertEquals(MAX_ATT_VALUE_SIZE, frameSizeFrom(negotiatedMtu = 517, reportedMax = DEFAULT_MAX_FRAME_SIZE))
    }

    @Test
    fun `falls back to the report where the platform negotiates on its own`() {
        // iOS: requestLargeMtu reports nothing, CoreBluetooth has already agreed a size.
        assertEquals(182, frameSizeFrom(negotiatedMtu = null, reportedMax = 182))
    }

    @Test
    fun `defaults when neither source is usable`() {
        assertEquals(DEFAULT_MAX_FRAME_SIZE, frameSizeFrom(negotiatedMtu = null, reportedMax = null))
        assertEquals(DEFAULT_MAX_FRAME_SIZE, frameSizeFrom(negotiatedMtu = 0, reportedMax = 0))
        assertEquals(DEFAULT_MAX_FRAME_SIZE, frameSizeFrom(negotiatedMtu = -1, reportedMax = -1))
    }

    @Test
    fun `a peer that negotiated downwards is respected`() {
        assertEquals(97, frameSizeFrom(negotiatedMtu = 100, reportedMax = 97))
    }

    @Test
    fun `an MTU at or below the ATT header cannot define a frame`() {
        assertEquals(DEFAULT_MAX_FRAME_SIZE, frameSizeFrom(negotiatedMtu = ATT_HEADER_SIZE, reportedMax = null))
    }
}
