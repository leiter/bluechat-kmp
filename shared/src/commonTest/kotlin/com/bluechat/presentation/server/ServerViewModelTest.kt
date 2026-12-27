package com.bluechat.presentation.server

import app.cash.turbine.test
import com.bluechat.data.ble.FixedBluetoothRadio
import com.bluechat.domain.model.RadioState
import com.bluechat.domain.model.ServerState
import com.bluechat.presentation.conversations.FakePeripheralServer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The server screen's state. Added in the 2026-12-27 housekeeping pass: this was one of two
 * ViewModels with no tests at all, which is a poor place to have none -- it decides which of
 * three competing explanations the user is given for a server that is not running.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ServerViewModelTest {

    private val dispatcher = StandardTestDispatcher()
    private val server = FakePeripheralServer()
    private val radio = FixedBluetoothRadio()

    @BeforeTest
    fun setup() = Dispatchers.setMain(dispatcher)

    @AfterTest
    fun tearDown() = Dispatchers.resetMain()

    private fun createViewModel() = ServerViewModel(server = server, radio = radio)

    @Test
    fun `the radio's problem outranks the server's own error`() = runTest {
        // Bluetooth being off is why the server failed, so saying "Failed to start server"
        // instead would send the user looking in the wrong place.
        server.setServerState(ServerState.Error)
        server.lastError.value = "Advertising failed with code 3"
        radio.state.value = RadioState.Off
        val viewModel = createViewModel()

        viewModel.state.test {
            awaitItem()
            dispatcher.scheduler.advanceUntilIdle()
            assertEquals(RadioState.Off.problem, expectMostRecentItem().errorMessage)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `with the radio on the server's own error is what is shown`() = runTest {
        server.setServerState(ServerState.Error)
        server.lastError.value = "Advertising failed with code 3"
        val viewModel = createViewModel()

        viewModel.state.test {
            awaitItem()
            dispatcher.scheduler.advanceUntilIdle()
            assertEquals("Advertising failed with code 3", expectMostRecentItem().errorMessage)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `a failed server with nothing to say still says something`() = runTest {
        server.setServerState(ServerState.Error)
        val viewModel = createViewModel()

        viewModel.state.test {
            awaitItem()
            dispatcher.scheduler.advanceUntilIdle()
            assertEquals("Failed to start server", expectMostRecentItem().errorMessage)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `the radio's message goes by itself when the radio comes back`() = runTest {
        // Derived, not latched: the whole point of the error pass. Nothing retires a latch,
        // and defects 20 and 21 were both an error that outlived its cause.
        radio.state.value = RadioState.Off
        val viewModel = createViewModel()

        viewModel.state.test {
            awaitItem()
            dispatcher.scheduler.advanceUntilIdle()
            assertEquals(RadioState.Off.problem, expectMostRecentItem().errorMessage)

            radio.state.value = RadioState.On
            dispatcher.scheduler.advanceUntilIdle()
            assertNull(expectMostRecentItem().errorMessage)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `a server waiting for Bluetooth is not advertising and is not an error`() = runTest {
        server.setServerState(ServerState.WaitingForBluetooth)
        radio.state.value = RadioState.Off
        val viewModel = createViewModel()

        viewModel.state.test {
            awaitItem()
            dispatcher.scheduler.advanceUntilIdle()
            val state = expectMostRecentItem()
            assertFalse(state.isAdvertising)
            assertEquals(ServerState.WaitingForBluetooth, state.serverState)
            // The radio's words, not "Failed to start server": it has not failed, it is waiting.
            assertEquals(RadioState.Off.problem, state.errorMessage)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `an advertising server says so and reports its clients`() = runTest {
        server.setServerState(ServerState.Advertising)
        server.setClients("AA:01", "BB:02")
        val viewModel = createViewModel()

        viewModel.state.test {
            awaitItem()
            dispatcher.scheduler.advanceUntilIdle()
            val state = expectMostRecentItem()
            assertTrue(state.isAdvertising)
            assertEquals(listOf("AA:01", "BB:02"), state.connectedClients.map { it.identifier })
            assertNull(state.errorMessage)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `start and stop reach the server`() = runTest {
        val viewModel = createViewModel()

        viewModel.startServer()
        viewModel.stopServer()
        dispatcher.scheduler.advanceUntilIdle()

        assertEquals(1, server.startCount)
        assertEquals(1, server.stopCount)
    }
}
