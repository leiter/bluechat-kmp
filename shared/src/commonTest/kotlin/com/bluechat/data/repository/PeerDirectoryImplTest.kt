package com.bluechat.data.repository

import com.bluechat.testing.InMemoryContactDao
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * What a chat screen asks the directory for, given its route argument -- which is a peer id
 * when the chat was opened from the chat list and a transport address when it was opened
 * straight from the picker (see `Routes`). Both have to work.
 */
class PeerDirectoryImplTest {

    private val peerId = "PU0ffeIURhNqg83PBRCkJosZgZVRALF6askdWy3Nj7U"
    private val address = "62:62:B3:72:6A:31"

    private fun directory() = InMemoryContactDao().let { dao -> dao to PeerDirectoryImpl(dao) }

    @Test
    fun `the name resolves from the transport address`() = runTest {
        val (_, peers) = directory()
        peers.remember(peerId = peerId, transportId = address, reachedAsServer = false, displayName = "Pixel2")

        assertEquals("Pixel2", peers.observeDisplayName(address).first())
        assertEquals(peerId, peers.observeConversationKey(address).first())
    }

    /**
     * Device session 2026-12-26: a chat opened from the chat list was titled "Chat" with no
     * peer name. Its route argument is the *peer id*, and the lookup understood only the
     * address, so the name came back null and the screen fell back to its placeholder.
     */
    @Test
    fun `the name resolves from the peer id too - device session 2026-12-26`() = runTest {
        val (_, peers) = directory()
        peers.remember(peerId = peerId, transportId = address, reachedAsServer = false, displayName = "Pixel2")

        assertEquals("Pixel2", peers.observeDisplayName(peerId).first())
        assertEquals(peerId, peers.observeConversationKey(peerId).first())
    }

    /** Nobody has announced themselves yet: the key stays whatever the caller was given. */
    @Test
    fun `an unknown id has no name and keeps its own key`() = runTest {
        val (_, peers) = directory()

        assertEquals(null, peers.observeDisplayName(address).first())
        assertEquals(address, peers.observeConversationKey(address).first())
    }
}
