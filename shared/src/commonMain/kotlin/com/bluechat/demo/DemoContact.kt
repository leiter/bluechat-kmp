package com.bluechat.demo

import com.bluechat.data.ble.simulated.SimulatedAir
import com.bluechat.data.ble.simulated.SimulatedCentral
import com.bluechat.data.ble.simulated.SimulatedPeripheralServer
import com.bluechat.data.identity.Ed25519
import com.bluechat.data.identity.KeyPairIdentity
import com.bluechat.domain.model.PeerMessage
import com.bluechat.domain.model.ServerState
import com.bluechat.domain.repository.AppPreferences
import com.bluechat.domain.repository.BlePeripheralServer
import com.bluechat.domain.repository.ThemePreference
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlin.uuid.Uuid

/**
 * A scripted second phone on the simulated air, so the app has someone to talk to.
 *
 * In both roles it reads every message (read receipt after a moment) and answers it:
 *  - as a **server**, it advertises as [NAME], so "New chat" finds it;
 *  - as a **client**, it joins this device's server whenever Server Mode starts.
 *
 * Two words change the reply, for testing what a simulator otherwise cannot:
 *  - a message containing **"long"** gets a reply spanning many frames;
 *  - a message containing **"later"** is answered after [LATER_DELAY_MILLIS], which leaves time
 *    to leave the chat or background the app and watch the notification arrive.
 */
internal class DemoContact(
    private val air: SimulatedAir,
    private val localServer: BlePeripheralServer,
    private val scope: CoroutineScope,
) {
    private val prefs = FixedPreferences(name = NAME)

    private val server = SimulatedPeripheralServer(
        air = air,
        address = DemoAddresses.CONTACT,
        prefs = prefs,
        identity = identity,
        scope = scope,
        confined = Dispatchers.Main,
        advertisedName = NAME,
    )
    private val client = SimulatedCentral(air, DemoAddresses.CONTACT, prefs, identity, scope)

    fun start() {
        server.startAdvertising()

        server.incomingMessages
            .filterIsInstance<PeerMessage.Text>()
            .onEach { message -> scope.launch { answerAsServer(message) } }
            .launchIn(scope)

        client.incomingMessages
            .filterIsInstance<PeerMessage.Text>()
            .onEach { message -> scope.launch { answerAsClient(message) } }
            .launchIn(scope)

        localServer.serverState
            .map { it == ServerState.Advertising }
            .distinctUntilChanged()
            .onEach { advertising -> if (advertising) scope.launch { joinLocalServer() } }
            .launchIn(scope)
    }

    private suspend fun joinLocalServer() {
        delay(JOIN_DELAY_MILLIS)
        client.connect(DemoAddresses.THIS_DEVICE)
        delay(READ_DELAY_MILLIS)
        runCatching {
            client.send(newId(), "Hi, I'm $NAME and I just joined your server. Write me something, or try \"long\" or \"later\".")
        }
    }

    private suspend fun answerAsServer(message: PeerMessage.Text) {
        delay(replyDelay(message.body, READ_DELAY_MILLIS))
        // By identity: the server addresses a client by who it is, not by the link the
        // message happened to arrive on.
        server.sendReadReceipt(message.peerId, message.messageId)
        delay(TYPING_MILLIS)
        // The other side may have left meanwhile; a demo reply is not worth an error.
        runCatching { server.sendTo(message.peerId, newId(), replyTo(message.body)) }
    }

    private suspend fun answerAsClient(message: PeerMessage.Text) {
        delay(replyDelay(message.body, READ_DELAY_MILLIS))
        client.sendReadReceipt(message.messageId)
        client.sendTypingIndicator(true)
        delay(TYPING_MILLIS)
        client.sendTypingIndicator(false)
        runCatching { client.send(newId(), replyTo(message.body)) }
    }

    private fun replyDelay(body: String, normal: Long) =
        if ("later" in body.lowercase()) LATER_DELAY_MILLIS else normal

    private fun replyTo(body: String): String = when {
        "long" in body.lowercase() -> buildString {
            append("Here is a long one, so it has to travel in many frames. ")
            repeat(30) { append("Line ${it + 1}: Grüße aus dem Simulator 👋. ") }
        }
        "later" in body.lowercase() -> "Sorry for the wait. You asked me to answer later: \"$body\""
        else -> "You said: \"$body\""
    }

    private fun newId() = Uuid.random().toString()

    private class FixedPreferences(name: String) : AppPreferences {
        override val displayName: Flow<String> = MutableStateFlow(name)
        override val themePreference: Flow<ThemePreference> = MutableStateFlow(ThemePreference.System)
        override suspend fun setDisplayName(name: String) {}
        override suspend fun setThemePreference(theme: ThemePreference) {}
    }

    companion object {
        const val NAME = "Demo Contact"

        /**
         * Derived from a fixed phrase, so the demo contact keeps one key -- and stays one
         * contact -- across launches. A real identity is random; this one is public by design.
         */
        internal val identity by lazy { KeyPairIdentity(Ed25519.sha256("bluechat demo contact".encodeToByteArray())) }
        private const val JOIN_DELAY_MILLIS = 2_000L
        private const val READ_DELAY_MILLIS = 800L
        private const val TYPING_MILLIS = 1_200L
        private const val LATER_DELAY_MILLIS = 10_000L
    }
}
