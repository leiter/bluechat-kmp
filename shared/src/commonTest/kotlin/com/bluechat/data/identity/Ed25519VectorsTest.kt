package com.bluechat.data.identity

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The Ed25519 test vectors of RFC 8032, section 7.1 (tests 1–3).
 *
 * The same test runs against BouncyCastle (Android/JVM) and CryptoKit (iOS simulator). If both
 * derive the RFC's public keys and accept the RFC's signatures, an Android phone and an iPhone
 * accept each other's handshake signatures.
 */
class Ed25519VectorsTest {
    private class Vector(val secret: String, val public: String, val message: String, val signature: String)

    private val vectors = listOf(
        Vector(
            secret = "9d61b19deffd5a60ba844af492ec2cc44449c5697b326919703bac031cae7f60",
            public = "d75a980182b10ab7d54bfed3c964073a0ee172f3daa62325af021a68f707511a",
            message = "",
            signature = "e5564300c360ac729086e2cc806e828a84877f1eb8e5d974d873e06522490155" +
                "5fb8821590a33bacc61e39701cf9b46bd25bf5f0595bbe24655141438e7a100b",
        ),
        Vector(
            secret = "4ccd089b28ff96da9db6c346ec114e0f5b8a319f35aba624da8cf6ed4fb8a6fb",
            public = "3d4017c3e843895a92b70aa74d1b7ebc9c982ccf2ec4968cc0cd55f12af4660c",
            message = "72",
            signature = "92a009a9f0d4cab8720e820b5f642540a2b27b5416503f8fb3762223ebdb69da" +
                "085ac1e43e15996e458f3613d0f11d8c387b2eaeb4302aeeb00d291612bb0c00",
        ),
        Vector(
            secret = "c5aa8df43f9f837bedb7442f31dcb7b166d38535076f094b85ce3a2e0b4458f7",
            public = "fc51cd8e6218a1a38da47ed00230f0580816ed13ba3303ac5deb911548908025",
            message = "af82",
            signature = "6291d657deec24024827e69c3abe01a30ce548a284743a445e3680d7db5ac3ac" +
                "18ff9b538d16f290ae67f760984dc6594a7c15e9716ed28dc027beceea1ec40a",
        ),
    )

    @Test
    fun `the public key is derived as in RFC 8032`() {
        vectors.forEach { v ->
            assertEquals(v.public, Ed25519.publicKeyOf(v.secret.hex()).toHex())
        }
    }

    /**
     * Not byte for byte: CryptoKit hedges Ed25519 with fresh randomness, so its signatures
     * differ from the RFC's (and from run to run) while staying valid. What interop needs is
     * that our signature verifies under the RFC's public key, which any implementation checks.
     */
    @Test
    fun `our signature with an RFC 8032 key verifies under its public key`() {
        vectors.forEach { v ->
            val signature = Ed25519.sign(v.secret.hex(), v.message.hex())
            assertEquals(Ed25519.SIGNATURE_BYTES, signature.size)
            assertTrue(Ed25519.verify(v.public.hex(), v.message.hex(), signature))
        }
    }

    @Test
    fun `the RFC 8032 signatures verify - and fail on a changed message or signature`() {
        vectors.forEach { v ->
            val public = v.public.hex()
            val message = v.message.hex()
            val signature = v.signature.hex()
            assertTrue(Ed25519.verify(public, message, signature))
            assertFalse(Ed25519.verify(public, message + 0x00, signature))
            val tampered = signature.copyOf().also { it[0] = (it[0].toInt() xor 1).toByte() }
            assertFalse(Ed25519.verify(public, message, tampered))
        }
    }

    private fun String.hex(): ByteArray = chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    private fun ByteArray.toHex(): String =
        joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }
}
