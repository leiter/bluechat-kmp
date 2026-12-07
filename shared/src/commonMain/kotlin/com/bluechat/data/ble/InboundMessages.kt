package com.bluechat.data.ble

import com.bluechat.data.protocol.Envelope
import com.bluechat.data.protocol.ProtocolCodec
import com.bluechat.data.protocol.toPeerMessage
import com.bluechat.domain.model.PeerMessage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.shareIn
import kotlin.time.Clock

/**
 * The raw notification stream of one live connection: the peer's transport id and the frames
 * it sends us.
 *
 * [admit] sees every decoded envelope first and returns what may reach the app, or `null`:
 * the link's handshake (M3, `LinkGate`) lives there.
 */
internal class InboundConnection(
    val transportId: String,
    val frames: Flow<ByteArray>,
    val admit: (Envelope) -> Envelope? = { it },
)

/**
 * Turns whatever connection is current into decoded messages, **decoding each frame exactly
 * once** no matter how many collectors there are.
 *
 * That guarantee is the reason this exists. The client role used to expose a cold flow that
 * ran [ProtocolCodec.decode] separately inside every collector, while all of them shared the
 * codec's one reassembler. There are two collectors whenever a chat is open: the
 * `IncomingMessageCoordinator` and the chat screen's typing listener. For a message split across
 * several frames, the first collector to see the last frame took the message, and the other
 * started a new partial that never completed. When the chat screen got there first, the
 * coordinator never saw the text, so it was neither stored nor notified: the message was
 * silently lost. The two collectors also ran on different threads against a reassembler that
 * is not thread-safe.
 *
 * Here a single upstream collection decodes, and the result is shared. It starts eagerly so
 * that, as before, the radio is subscribed as soon as a connection exists. Messages arriving
 * while nobody collects are dropped (no replay), which matches the old behaviour: the
 * coordinator collects for the whole process lifetime.
 *
 * @param connection the current connection, or `null` while there is none. A new connection
 *   (e.g. after a reconnect) replaces the old stream.
 * @param scope where the single decoding collector runs. All decoding happens there.
 * @param onStreamError called when a connection's frame stream fails. That connection then
 *   yields nothing more; the next one is picked up normally.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal fun inboundMessages(
    connection: Flow<InboundConnection?>,
    codec: ProtocolCodec,
    scope: CoroutineScope,
    onStreamError: (Throwable) -> Unit,
): SharedFlow<PeerMessage> =
    connection
        .flatMapLatest { current ->
            if (current == null) {
                emptyFlow()
            } else {
                current.frames
                    .mapNotNull { frame ->
                        // Frames are reassembled before being decoded; a partial message
                        // yields null and is simply not emitted.
                        codec.decode(current.transportId, frame, Clock.System.now().toEpochMilliseconds())
                            ?.let(current.admit)
                            ?.toPeerMessage(current.transportId)
                    }
                    .catch { e -> onStreamError(e) }
            }
        }
        .shareIn(scope, SharingStarted.Eagerly)
