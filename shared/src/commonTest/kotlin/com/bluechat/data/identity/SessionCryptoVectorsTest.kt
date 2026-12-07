package com.bluechat.data.identity

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The F1 primitives against their RFCs, on BouncyCastle (Android/JVM) and CryptoKit (iOS
 * simulator) alike: if both reproduce these, an Android phone and an iPhone agree on the keys
 * and can open each other's boxes.
 */
class SessionCryptoVectorsTest {

    // RFC 7748 §6.1
    private val alicePrivate = "77076d0a7318a57d3c16c17251b26645df4c2f87ebc0992ab177fba51db92c2a"
    private val alicePublic = "8520f0098930a754748b7ddcb43ef75a0dbf3a0d26381af4eba4a98eaa9b4e6a"
    private val bobPrivate = "5dab087e624a8a4b79e17f8b83800ee66f3bb1292618b6fd1c2f8b27ff88e0eb"
    private val bobPublic = "de9edb7d7b7dc1b4d35b61c2ece435373f8343c85b78674dadfc7e146f882b4f"
    private val shared = "4a5d9d5ba4ce2de1728e3bf480350f25e07e21c947d19e3376f09b3c1e161742"

    @Test
    fun `X25519 derives the RFC 7748 public keys and shared secret - both ways`() {
        val alice = SessionCrypto.ephemeralKeyFrom(alicePrivate.hex())
        val bob = SessionCrypto.ephemeralKeyFrom(bobPrivate.hex())
        assertEquals(alicePublic, alice.publicKey.toHex())
        assertEquals(bobPublic, bob.publicKey.toHex())
        assertEquals(shared, alice.agree(bob.publicKey)?.toHex())
        assertEquals(shared, bob.agree(alice.publicKey)?.toHex())
    }

    @Test
    fun `X25519 refuses a malformed key and a low-order point`() {
        val key = SessionCrypto.newEphemeralKey()
        assertNull(key.agree(ByteArray(31)))
        // The all-zero point is of low order: the "shared secret" would be all zeros.
        assertNull(key.agree(ByteArray(32)))
    }

    // RFC 8439 §2.8.2
    private val plaintext =
        "Ladies and Gentlemen of the class of '99: If I could offer you only one tip for the future, sunscreen would be it."
    private val aad = "50515253c0c1c2c3c4c5c6c7"
    private val key = "808182838485868788898a8b8c8d8e8f909192939495969798999a9b9c9d9e9f"
    private val nonce = "070000004041424344454647"
    private val ciphertext =
        "d31a8d34648e60db7b86afbc53ef7ec2a4aded51296e08fea9e2b5a736ee62d63dbea45e8ca9671282fafb69da92728b" +
            "1a71de0a9e060b2905d6a5b67ecd3b3692ddbd7f2d778b8c9803aee328091b58fab324e4fad675945585808b4831d7bc" +
            "3ff4def08e4b7a9de576d26586cec64b6116"
    private val tag = "1ae10b594f09e26a7e902ecbd0600691"

    @Test
    fun `ChaCha20-Poly1305 opens the RFC 8439 example - and nothing tampered`() {
        // Opening proves the same as sealing would: the tag verifies only for exactly the RFC's
        // ciphertext under this key, nonce and AAD. (Sealing under a fixed nonce is refused by
        // the JDK after this key and nonce were used once, rightly.)
        assertEquals(114, plaintext.encodeToByteArray().size)
        assertEquals(114, ciphertext.hex().size)
        val sealingKey = SessionCrypto.SealingKey(key.hex())
        val box = (nonce + ciphertext + tag).hex()
        assertContentEquals(plaintext.encodeToByteArray(), sealingKey.open(box, aad.hex()))

        val flipped = box.copyOf().also { it[20] = (it[20].toInt() xor 1).toByte() }
        assertNull(sealingKey.open(flipped, aad.hex()))
        assertNull(sealingKey.open(box, "00".hex()))
    }

    @Test
    fun `a box sealed here opens there - with a fresh nonce each time`() {
        val raw = SessionCrypto.newEphemeralKey().publicKey // any 32 bytes will do as a key
        val one = SessionCrypto.SealingKey(raw)
        val two = SessionCrypto.SealingKey(raw)
        val a = one.seal("hi".encodeToByteArray(), "1".encodeToByteArray())
        val b = one.seal("hi".encodeToByteArray(), "1".encodeToByteArray())
        assertEquals("hi", two.open(a, "1".encodeToByteArray())?.decodeToString())
        assertTrue(!a.contentEquals(b), "two boxes of the same text were identical: the nonce was reused")
    }

    private fun String.hex(): ByteArray = chunked(2).map { it.toInt(16).toByte() }.toByteArray()
    private fun ByteArray.toHex(): String = joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }
}
