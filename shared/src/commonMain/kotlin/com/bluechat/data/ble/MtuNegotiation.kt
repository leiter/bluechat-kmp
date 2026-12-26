package com.bluechat.data.ble

import com.juul.kable.Peripheral

/**
 * Asks for a larger ATT MTU once connected, and reports what was agreed.
 *
 * Android keeps the 23-byte default unless the central explicitly asks for more, and 23 leaves
 * only 20 usable bytes per write. iOS negotiates on its own, so its actual is a no-op and
 * returns null; what it agreed is read from `maximumWriteValueLengthForType` instead.
 *
 * **Why this returns the MTU** (defect #18). `maximumWriteValueLengthForType` reads a state
 * kable fills in from `onMtuChanged`, and that callback hands the awaited channel the event
 * *before* it stores the value:
 *
 * ```kotlin
 * onMtuChanged.trySendOrLog(event)                    // unblocks requestMtu()
 * if (status == GATT_SUCCESS) this.mtu.value = mtu    // ... then stores it
 * ```
 *
 * So a caller that returns from `requestMtu` and immediately reads that state can beat the
 * binder thread to it, read null, and frame the whole link at 20 bytes -- observed on a device
 * on roughly one reconnect in four, 1 ms after a `status=0` negotiation of 517. The value
 * returned here comes from the event itself, so it cannot race.
 *
 * @return the agreed ATT MTU, or null where the platform does not report one.
 */
internal expect suspend fun Peripheral.requestLargeMtu(): Int?

/** The largest MTU defined by the spec; peers are free to negotiate downwards. */
internal const val DESIRED_MTU: Int = 517

/** An ATT write carries a 3-byte header, so a frame is the MTU less that. */
internal const val ATT_HEADER_SIZE: Int = 3

/**
 * The largest value an ATT attribute may hold (Bluetooth Core, Vol 3 Part F): 512 octets.
 *
 * `MTU - 3` is 514 at the 517 we ask for, which is *two bytes over* what a characteristic may
 * accept. A frame that big is rejected by the stack, and because only a message long enough to
 * need a second frame ever fills a frame completely, short messages went through and anything
 * past ~125 characters failed with nothing reaching the peer at all (device session
 * 2026-12-26). Cap here, not at the call sites.
 */
internal const val MAX_ATT_VALUE_SIZE: Int = 512

/**
 * How many payload bytes one write may carry, from the two things that can tell us.
 *
 * Both are lower bounds that are only ever wrong by being too small (see [requestLargeMtu]),
 * so the larger one wins. Neither being usable means the ATT default.
 *
 * @param negotiatedMtu what [requestLargeMtu] agreed, if the platform reports it.
 * @param reportedMax what `maximumWriteValueLengthForType` says, if it could be read.
 */
internal fun frameSizeFrom(negotiatedMtu: Int?, reportedMax: Int?): Int {
    val fromNegotiation = negotiatedMtu?.minus(ATT_HEADER_SIZE)?.takeIf { it > 0 }
    val fromReport = reportedMax?.takeIf { it > 0 }
    return minOf(
        maxOf(
            fromNegotiation ?: KableCentralController.DEFAULT_MAX_FRAME_SIZE,
            fromReport ?: KableCentralController.DEFAULT_MAX_FRAME_SIZE,
        ),
        MAX_ATT_VALUE_SIZE,
    )
}
