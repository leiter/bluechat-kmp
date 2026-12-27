package com.bluechat.data.identity

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PeerIdsTest {
    @Test
    fun `a peer id is the public key - 43 characters of base64url`() {
        val identity = KeyPairIdentity.generate()
        assertEquals(43, identity.peerId.length)
        assertTrue(identity.peerId.all { it.isLetterOrDigit() || it == '-' || it == '_' })
        assertTrue(PeerIds.isKey(identity.peerId))
        assertEquals(identity.peerId, PeerIds.fromPublicKey(PeerIds.publicKeyOf(identity.peerId)!!))
    }

    @Test
    fun `a pre-M3 id is not a key - and has no fingerprint`() {
        val old = "6f1c2d3e-0000-4000-8000-000000000001"
        assertFalse(PeerIds.isKey(old))
        assertNull(PeerIds.fingerprint(old))
        assertFalse(PeerIds.isKey(""))
        assertFalse(PeerIds.isKey("demo-contact"))
    }

    @Test
    fun `the fingerprint is five groups of four hex digits - stable for a key`() {
        val id = KeyPairIdentity.generate().peerId
        val fingerprint = PeerIds.fingerprint(id)!!
        assertTrue(Regex("^[0-9A-F]{4}( [0-9A-F]{4}){4}$").matches(fingerprint), fingerprint)
        assertEquals(fingerprint, PeerIds.fingerprint(id))
        assertNotEquals(fingerprint, PeerIds.fingerprint(KeyPairIdentity.generate().peerId))
    }

    @Test
    fun `a stored key comes back as the same identity`() {
        val store = object : com.bluechat.domain.identity.IdentityKeyStore {
            var key: ByteArray? = null
            override fun load() = key
            override fun save(privateKey: ByteArray) { key = privateKey }
            override fun clear() { key = null }
        }
        val first = KeyPairIdentity.loadOrCreate(store)
        val again = KeyPairIdentity.loadOrCreate(store)
        assertEquals(first.peerId, again.peerId)
    }

    @Test
    fun `an unreadable stored key is replaced by a new identity`() {
        val store = object : com.bluechat.domain.identity.IdentityKeyStore {
            var saved: ByteArray? = null
            override fun load(): ByteArray? = throw IllegalStateException("wrapping key gone")
            override fun save(privateKey: ByteArray) { saved = privateKey }
            override fun clear() { saved = null }
        }
        val identity = KeyPairIdentity.loadOrCreate(store)
        assertTrue(PeerIds.isKey(identity.peerId))
        assertEquals(32, store.saved?.size)
    }
}
