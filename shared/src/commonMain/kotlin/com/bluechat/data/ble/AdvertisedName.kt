package com.bluechat.data.ble

/**
 * The display name a server advertises, so the device picker can show who is there before
 * anyone connects (M1). Until now the picker showed the phone's cached Bluetooth name or a MAC
 * address for any device it had never connected to.
 *
 * **Where it goes.** The advertisement is full: flags plus the 128-bit service UUID take 21 of
 * its 31 bytes. The scan response has its own 31 bytes, and an Android server puts the name
 * there as *service data* under our own service UUID: 2 bytes of header, 16 of UUID, leaving
 * [MAX_PAYLOAD_BYTES] for us. Service data keyed on our own UUID needs no assigned number, so
 * unlike manufacturer data it is fine in a release.
 *
 * An iOS server cannot advertise service data (CoreBluetooth takes only a local name and
 * service UUIDs), so it advertises the name as its local name, which the scanner already
 * reads. The phone's own Bluetooth name is never touched (defects #7, #9).
 *
 * **Payload:** one format byte ([FORMAT]), then the name in UTF-8, cut to fit at a character
 * boundary. That is 12 bytes: 12 letters of a Latin name, fewer with accents or emoji. It is a
 * hint for first contact; the full name arrives in the profile on connect.
 */
object AdvertisedName {
    /** Bumped if the payload ever changes shape; a scanner ignores formats it does not know. */
    const val FORMAT: Byte = 1

    /** The scan response's 31 bytes minus the service data header (2) and the UUID (16). */
    const val MAX_PAYLOAD_BYTES = 13
    const val MAX_NAME_BYTES = MAX_PAYLOAD_BYTES - 1

    fun encode(displayName: String): ByteArray =
        byteArrayOf(FORMAT) + truncateUtf8(displayName.trim(), MAX_NAME_BYTES)

    /** The name in [payload], or `null` if it is not ours, of an unknown format, or blank. */
    fun decode(payload: ByteArray?): String? {
        if (payload == null || payload.isEmpty() || payload[0] != FORMAT) return null
        return payload.copyOfRange(1, payload.size).decodeToString().trim().takeIf { it.isNotEmpty() }
    }

    /**
     * The longest prefix of [text] whose UTF-8 encoding fits [maxBytes], never splitting a
     * character. A cut through a multi-byte sequence would decode as U+FFFD on the other side.
     */
    internal fun truncateUtf8(text: String, maxBytes: Int): ByteArray {
        val bytes = text.encodeToByteArray()
        if (bytes.size <= maxBytes) return bytes
        var end = maxBytes
        // Back up over continuation bytes (10xxxxxx) to the start of the cut character.
        while (end > 0 && (bytes[end].toInt() and 0xC0) == 0x80) end--
        return bytes.copyOfRange(0, end)
    }
}
