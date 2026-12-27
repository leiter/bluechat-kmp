package com.bluechat.presentation.server

import app.cash.turbine.test
import com.bluechat.domain.messaging.MessageSender
import com.bluechat.domain.model.ChatMessage
import com.bluechat.domain.model.DeliveryStatus
import com.bluechat.presentation.chat.FakeBleController
import com.bluechat.presentation.chat.FakeChatRepository
import com.bluechat.presentation.chat.FakeMessageQueue
import com.bluechat.presentation.chat.FakePeerDirectory
import com.bluechat.presentation.conversations.FakeConversationRepository
import com.bluechat.presentation.conversations.FakePeripheralServer
import com.bluechat.testing.InMemoryConversationDirectory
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
import kotlin.test.assertTrue

/**
 * The server's group thread. Added in the 2026-12-27 housekeeping pass, as the second of the
 * two ViewModels that had no tests.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class BroadcastChatViewModelTest {

    private val dispatcher = StandardTestDispatcher()
    private val server = FakePeripheralServer()
    private val chat = FakeChatRepository()

    private val broadcastId = BroadcastChatViewModel.BROADCAST_DEVICE_ID

    @BeforeTest
    fun setup() = Dispatchers.setMain(dispatcher)

    @AfterTest
    fun tearDown() = Dispatchers.resetMain()

    private fun createViewModel(): BroadcastChatViewModel {
        val peers = FakePeerDirectory(broadcastId)
        return BroadcastChatViewModel(
            server = server,
            chatRepository = chat,
            sender = MessageSender(
                chat,
                FakeMessageQueue(),
                FakeBleController(),
                server,
                FakeConversationRepository(),
                InMemoryConversationDirectory(peers),
                peers,
            ),
        )
    }

    @Test
    fun `the group thread's messages are what the screen shows`() = runTest {
        chat.addMessage(
            ChatMessage(
                conversationId = broadcastId,
                message = "hello everyone",
                isFromLocalUser = false,
                messageUuid = "m1",
            ),
        )
        val viewModel = createViewModel()

        viewModel.state.test {
            awaitItem()
            dispatcher.scheduler.advanceUntilIdle()
            assertEquals(listOf("hello everyone"), expectMostRecentItem().messages.map { it.message })
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `a blank message is not sent`() = runTest {
        val viewModel = createViewModel()

        viewModel.sendMessage("   ")
        dispatcher.scheduler.advanceUntilIdle()

        assertEquals(emptyList(), chat.insertedMessages)
        assertEquals(emptyList(), server.sentToAll)
    }

    @Test
    fun `a group message is stored under the broadcast id and goes to every client`() = runTest {
        server.sendToAllReaches = 2
        val viewModel = createViewModel()

        viewModel.sendMessage("everyone hello")
        dispatcher.scheduler.advanceUntilIdle()

        assertEquals(listOf("everyone hello"), server.sentToAll)
        val stored = chat.insertedMessages.single()
        assertEquals(broadcastId, stored.conversationId)
        assertTrue(stored.isFromLocalUser)
        assertEquals(listOf(stored.id to DeliveryStatus.Sent), chat.statusUpdates)
    }

    @Test
    fun `with nobody connected a group message is not reported as sent`() = runTest {
        // It is stored, because the user wrote it, but "Sent" would be a lie: sendToAll
        // reached nobody. The same rule as a direct message that could not be handed over.
        server.sendToAllReaches = 0
        val viewModel = createViewModel()

        viewModel.sendMessage("anyone there")
        dispatcher.scheduler.advanceUntilIdle()

        val stored = chat.insertedMessages.single()
        assertEquals(broadcastId, stored.conversationId)
        assertEquals(1, chat.statusUpdates.size)
        assertTrue(chat.statusUpdates.single().second != DeliveryStatus.Sent)
    }
}
