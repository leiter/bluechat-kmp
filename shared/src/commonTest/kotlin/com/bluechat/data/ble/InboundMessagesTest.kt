package com.bluechat.data.ble

import com.bluechat.data.protocol.Envelope
import com.bluechat.data.protocol.ProtocolCodec
import com.bluechat.domain.model.PeerMessage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The client's inbound stream must decode each frame once and give every collector every
 * message. In the app there are two collectors whenever a chat is open: the coordinator, which
 * stores and notifies, and the chat screen's typing listener.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class InboundMessagesTest {

    private var nextId = 0
    private val sender = ProtocolCodec(nextMessageId = { nextId++ })

    private val text = Envelope.Text(
        senderId = "peer-bob",
        messageId = "m-1",
        sentAt = 0L,
        body = "long enough to need many twenty-byte frames on the default MTU",
    )

    /**
     * Runs [block] with a scope on the test scheduler for the decoder and the collectors.
     * Not `backgroundScope`: `advanceUntilIdle()` stops once only background work is left.
     */
    private fun runWithScope(block: suspend TestScope.(CoroutineScope) -> Unit) = runTest {
        val scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        try {
            block(scope)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `two collectors both receive a multi-frame message delivered frame by frame`() = runWithScope { scope ->
        val frames = MutableSharedFlow<ByteArray>(extraBufferCapacity = 64)
        val messages = inboundMessages(
            connection = MutableStateFlow(InboundConnection("addr-bob", frames)),
            codec = ProtocolCodec(nextMessageId = { 0 }),
            scope = scope,
            onStreamError = {},
        )

        val coordinatorSaw = mutableListOf<String>()
        val chatScreenSaw = mutableListOf<String>()
        messages.filterIsInstance<PeerMessage.Text>().onEach { coordinatorSaw += it.body }.launchIn(scope)
        messages.filterIsInstance<PeerMessage.Text>().onEach { chatScreenSaw += it.body }.launchIn(scope)
        advanceUntilIdle()

        // One frame at a time, letting every collector run in between: a radio does not hand
        // over a whole message at once, and that is what made two decoders trip each other up.
        for (frame in sender.encode(text, maxFrameSize = 20)) {
            frames.emit(frame)
            advanceUntilIdle()
        }

        assertEquals(listOf(text.body), coordinatorSaw)
        assertEquals(listOf(text.body), chatScreenSaw)
    }

    @Test
    fun `a new connection replaces the old stream`() = runWithScope { scope ->
        val first = MutableSharedFlow<ByteArray>(extraBufferCapacity = 64)
        val second = MutableSharedFlow<ByteArray>(extraBufferCapacity = 64)
        val connection = MutableStateFlow<InboundConnection?>(InboundConnection("addr-1", first))
        val messages = inboundMessages(connection, ProtocolCodec(nextMessageId = { 0 }), scope) {}

        val seen = mutableListOf<String>()
        messages.onEach { seen += it.transportId }.launchIn(scope)
        advanceUntilIdle()

        connection.value = InboundConnection("addr-2", second)
        advanceUntilIdle()
        sender.encode(text, maxFrameSize = 512).forEach { first.emit(it) }
        sender.encode(text, maxFrameSize = 512).forEach { second.emit(it) }
        advanceUntilIdle()

        assertEquals(listOf("addr-2"), seen)
    }
}
