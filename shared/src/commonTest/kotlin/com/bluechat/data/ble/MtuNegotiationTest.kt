package com.bluechat.data.ble

import com.bluechat.data.ble.KableCentralController.Companion.DEFAULT_MAX_FRAME_SIZE
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * [frameSizeFrom] is the whole of defect #18: the link used to be framed from whichever of
 * the two sources was read, and one of them can momentarily read as "nothing".
 */
class MtuNegotiationTest {

    @Test
    fun `uses the negotiated MTU less the ATT header`() {
        assertEquals(514, frameSizeFrom(negotiatedMtu = 517, reportedMax = 514))
    }

    @Test
    fun `defect 18 - a negotiated MTU survives kable not having stored it yet`() {
        // The race: requestMtu returned 517, and the state behind maximumWriteValueLengthForType
        // has not been written, so it still answers with the 23-byte default's 20 bytes.
        assertEquals(514, frameSizeFrom(negotiatedMtu = 517, reportedMax = DEFAULT_MAX_FRAME_SIZE))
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
