package com.bluechat.data.backup

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * PBKDF2 comes from BouncyCastle on Android and CommonCrypto on iOS. A round trip on one
 * platform cannot show that a file written on the other opens; the same known answers can.
 * Expected values from Python's `hashlib.pbkdf2_hmac`.
 */
class BackupCryptoTest {

    @Test
    fun `the key matches the reference implementation`() {
        assertEquals(
            "867f70cf1ade02cff3752599a3a53dc4af34c7a669815ae5d513554e1c8cf252",
            BackupCrypto.deriveKey("password", "salt".encodeToByteArray(), iterations = 1).toHexString(),
        )
    }

    @Test
    fun `a passphrase outside ASCII gives the same key everywhere`() {
        assertEquals(
            "fdb61f90adf46f6d26a95b8151e3f9f895193185018e17d07c8015e3ecd48fbc",
            BackupCrypto.deriveKey(
                "p\u00e4ssw\u00f6rd-f\u00fcr-sp\u00e4ter",
                ByteArray(16) { it.toByte() },
                iterations = 1_000,
            ).toHexString(),
        )
    }
}
