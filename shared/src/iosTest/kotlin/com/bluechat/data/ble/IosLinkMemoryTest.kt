package com.bluechat.data.ble

import com.bluechat.data.identity.SecretSlot
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The link memory's bookkeeping over an in-memory slot: a test process on the simulator has no
 * Keychain. The Keychain code itself is `KeychainItem`, which the app's identity key uses too.
 */
class IosLinkMemoryTest {
    private class InMemorySlot : SecretSlot {
        var value: ByteArray? = null
        override fun load() = value
        override fun save(value: ByteArray) { this.value = value }
        override fun delete() { value = null }
    }

    private val item = InMemorySlot()
    private val memory = IosLinkMemory(item)

    @Test
    fun `links and their session keys survive in the Keychain - and are forgotten`() {
        val session = RememberedSession(sendKey = "s".repeat(43), receiveKey = "r".repeat(43), epoch = 2)
        memory.remember("a", RememberedLink("peer-a", verified = true, name = "Anna", session = session))
        memory.remember("b", RememberedLink("peer-b", verified = false))

        val again = IosLinkMemory(item).recall()
        assertEquals(session, again["a"]?.session)
        assertEquals(setOf("a", "b"), again.keys)

        memory.forget("a")
        assertEquals(setOf("b"), memory.recall().keys)
        memory.forgetAll()
        assertTrue(memory.recall().isEmpty())
        assertNull(item.load())
    }

    @Test
    fun `a slot that cannot be read or written costs only the resume - nothing throws`() {
        val broken = object : SecretSlot {
            override fun load(): ByteArray? = error("Keychain read failed: -25291")
            override fun save(value: ByteArray) = error("Keychain write failed: -25291")
            override fun delete() {}
        }
        val memory = IosLinkMemory(broken)
        memory.remember("a", RememberedLink("peer-a", verified = true))
        assertTrue(memory.recall().isEmpty())
    }
}
