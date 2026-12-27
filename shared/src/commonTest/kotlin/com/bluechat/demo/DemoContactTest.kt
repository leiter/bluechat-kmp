package com.bluechat.demo

import com.bluechat.data.ble.simulated.SimulatedAir
import com.bluechat.domain.model.ConnectionState
import com.bluechat.testing.SimulatedDevice
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The demo contact's script, against a full app stack standing in for "this device". Runs in
 * virtual time, so its delays cost nothing.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class DemoContactTest {

    @BeforeTest
    fun setUp() {
        Dispatchers.setMain(StandardTestDispatcher())
    }

    @AfterTest
    fun tearDown() {
        scopes.forEach { it.cancel() }
        Dispatchers.resetMain()
    }

    private val scopes = mutableListOf<CoroutineScope>()

    private fun TestScope.newScope() =
        CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler)).also { scopes += it }

    private class World(val me: SimulatedDevice)

    private fun TestScope.world(): World {
        val air = SimulatedAir(frameSize = 185)
        val me = SimulatedDevice(air, "Me", newScope(), address = DemoAddresses.THIS_DEVICE)
        DemoContact(air = air, localServer = me.server, scope = newScope()).start()
        advanceUntilIdle()
        return World(me)
    }

    private val contactId = DemoContact.identity.peerId

    @Test
    fun `the demo contact can be found by scanning - under its name`() = runTest {
        val w = world()

        w.me.client.startScan()

        assertEquals(listOf(DemoContact.NAME), w.me.client.scannedDevices.value.map { it.name })
    }

    @Test
    fun `as a server it reads and answers a message`() = runTest {
        val w = world()
        w.me.client.connect(DemoAddresses.CONTACT)
        advanceUntilIdle()

        w.me.clientChat(DemoAddresses.CONTACT).sendMessage("hello")
        advanceUntilIdle()

        val conversation = w.me.messagesIn(contactId)
        assertEquals("Read", conversation.first { it.isFromLocalUser }.deliveryStatus)
        assertEquals("You said: \"hello\"", conversation.single { !it.isFromLocalUser }.message)
        assertEquals(DemoContact.NAME, w.me.notifier.shown.single().senderName)
    }

    @Test
    fun `it joins this device's server when Server Mode starts - and greets`() = runTest {
        val w = world()

        w.me.server.startAdvertising()
        advanceUntilIdle()

        assertEquals(listOf(DemoAddresses.CONTACT), w.me.server.connectedClients.value.map { it.identifier })
        assertTrue(w.me.messagesIn(contactId).single().message.startsWith("Hi, I'm ${DemoContact.NAME}"))
    }

    @Test
    fun `as a client of this device's server it answers too`() = runTest {
        val w = world()
        w.me.server.startAdvertising()
        advanceUntilIdle()

        w.me.serverChat(DemoAddresses.CONTACT).sendMessage("how are you?")
        advanceUntilIdle()

        assertEquals("Read", w.me.messagesIn(contactId).single { it.isFromLocalUser }.deliveryStatus)
        assertEquals(
            "You said: \"how are you?\"",
            w.me.messagesIn(contactId).last { !it.isFromLocalUser }.message,
        )
    }

    @Test
    fun `the long keyword gets a reply that spans many frames`() = runTest {
        val w = world()
        w.me.client.connect(DemoAddresses.CONTACT)
        advanceUntilIdle()

        w.me.clientChat(DemoAddresses.CONTACT).sendMessage("send me something long")
        advanceUntilIdle()

        val reply = w.me.messagesIn(contactId).single { !it.isFromLocalUser }.message
        assertTrue(reply.encodeToByteArray().size > 185 * 3)
        assertTrue("Line 30" in reply)
    }

    @Test
    fun `the later keyword waits ten seconds before reading and answering`() = runTest {
        val w = world()
        w.me.client.connect(DemoAddresses.CONTACT)
        advanceUntilIdle()

        w.me.clientChat(DemoAddresses.CONTACT).sendMessage("answer me later")
        advanceTimeBy(9_000)
        assertTrue(w.me.messagesIn(contactId).none { !it.isFromLocalUser })
        assertEquals("Sent", w.me.messagesIn(contactId).single().deliveryStatus)

        advanceUntilIdle()
        assertEquals(1, w.me.messagesIn(contactId).count { !it.isFromLocalUser })
    }

    @Test
    fun `stopping Server Mode drops the demo contact - restarting brings it back`() = runTest {
        val w = world()
        w.me.server.startAdvertising()
        advanceUntilIdle()

        w.me.server.stopAdvertising()
        advanceUntilIdle()
        assertTrue(w.me.server.connectedClients.value.isEmpty())

        w.me.server.startAdvertising()
        advanceUntilIdle()
        assertEquals(listOf(DemoAddresses.CONTACT), w.me.server.connectedClients.value.map { it.identifier })
        assertEquals(ConnectionState.Disconnected, w.me.client.connectionState.value)
    }
}
