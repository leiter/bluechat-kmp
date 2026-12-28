package com.bluechat.presentation.navigation

import com.bluechat.domain.model.ConversationKind
import com.bluechat.domain.model.Conversation
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class RoutesTest {

    private val group = conversation(Conversation.BROADCAST_ID, isGroup = true)
    private val client = conversation("peer-1", transportId = "AA:BB")
    private val server = conversation("peer-2", transportId = "CC:DD")
    private val all = listOf(group, client, server)

    @Test
    fun conversationsOpenInTheRoleThatCanReachThem() {
        assertEquals(Routes.BROADCAST, Routes.forConversation(group, serverSide = false))
        assertEquals("chat/peer-1", Routes.forConversation(client, serverSide = false))
        // One chat route since M4: a peer that dialled us opens the same screen, keyed on the
        // address its link is on, because that is what the server knows it by.
        assertEquals("chat/CC:DD", Routes.forConversation(server, serverSide = true))
    }

    @Test
    fun aTopicOpensTheScreenOfItsPersonToldWhichTopic() {
        val topic = conversation("topic-1", transportId = "AA:BB")
            .copy(kind = ConversationKind.Topic, peerId = "peer-1")
        assertEquals("chat/peer-1?topic=topic-1", Routes.forConversation(topic, serverSide = false))
        assertEquals("chat/AA:BB?topic=topic-1", Routes.forConversation(topic, serverSide = true))
        // The direct chat with the same person is still the plain route.
        assertEquals("chat/peer-1", Routes.forConversation(client, serverSide = false))
    }

    @Test
    fun anOpenTopicIsSelectedRatherThanTheDirectChatWithItsPerson() {
        assertEquals("topic-1", Routes.selectedConversationId(Routes.CHAT, "peer-1", all, topic = "topic-1"))
        assertEquals("topic-1", Routes.selectedConversationId(Routes.CHAT, "CC:DD", all, topic = "topic-1"))
    }

    @Test
    fun aServerSidePeerWithoutAddressFallsBackToTheClientChat() {
        val noAddress = conversation("peer-3", transportId = null)
        assertEquals("chat/peer-3", Routes.forConversation(noAddress, serverSide = true))
    }

    @Test
    fun theOpenChatIsFoundWhicheverIdItWasOpenedWith() {
        // From the list: keyed on the conversation id.
        assertEquals("peer-1", Routes.selectedConversationId(Routes.CHAT, "peer-1", all))
        // From the device picker: keyed on the address.
        assertEquals("peer-1", Routes.selectedConversationId(Routes.CHAT, "AA:BB", all))
        // A peer that dialled us: the same route, keyed on the address its link is on.
        assertEquals("peer-2", Routes.selectedConversationId(Routes.CHAT, "CC:DD", all))
        assertEquals(Conversation.BROADCAST_ID, Routes.selectedConversationId(Routes.BROADCAST, null, all))
    }

    @Test
    fun nothingIsSelectedOutsideAChat() {
        assertNull(Routes.selectedConversationId(Routes.SETTINGS, null, all))
        assertNull(Routes.selectedConversationId(Routes.CONVERSATIONS, null, all))
        assertNull(Routes.selectedConversationId(Routes.CHAT, "unknown", all))
    }

    // ---- M4: where a group opens ----

    @Test
    fun `a group we belong to opens the host's chat - carrying the group - M4`() {
        // Mechanically a topic whose person is the host: same screen, same link, same outbox.
        val group = conversation("group-1", isGroup = true, transportId = "AA:HOST").copy(hostId = "host")

        assertEquals("chat/AA:HOST?topic=group-1", Routes.forConversation(group, serverSide = false))
    }

    @Test
    fun `a group we host opens on its own id - there is no one person behind it`() {
        // A host dials nobody, so its row carries no address and the screen is the group's.
        val group = conversation("group-1", isGroup = true, transportId = null).copy(hostId = "us")

        assertEquals("chat/group-1", Routes.forConversation(group, serverSide = true))
    }

    @Test
    fun `the old broadcast thread still opens its own screen`() {
        // No membership and no host, so there is nothing for the group screen to resolve.
        val broadcast = conversation(Conversation.BROADCAST_ID, isGroup = true)

        assertEquals(Routes.BROADCAST, Routes.forConversation(broadcast, serverSide = true))
    }

    @Test
    fun `the broadcast route selects the broadcast thread and not a real group - M4`() {
        // `firstOrNull { it.isGroup }` was written when the only group was `broadcast`. An M4
        // group is also `isGroup`, so a list that happens to hold one first highlighted the
        // wrong row beside the open broadcast thread on a two-pane screen.
        val realGroup = conversation("04aa270a-a-real-m4-group", isGroup = true)
        val broadcast = conversation(Conversation.BROADCAST_ID, isGroup = true)

        assertEquals(
            Conversation.BROADCAST_ID,
            Routes.selectedConversationId(Routes.BROADCAST, null, listOf(realGroup, broadcast)),
        )
    }

    @Test
    fun `the broadcast route selects nothing when there is no broadcast thread - M4`() {
        val realGroup = conversation("04aa270a-a-real-m4-group", isGroup = true)

        assertEquals(null, Routes.selectedConversationId(Routes.BROADCAST, null, listOf(realGroup)))
    }

    private fun conversation(id: String, isGroup: Boolean = false, transportId: String? = null) = Conversation(
        conversationId = id,
        title = id,
        lastMessageAt = 0L,
        preview = null,
        previewIsFromLocalUser = false,
        unreadCount = 0,
        isGroup = isGroup,
        isKnownContact = !isGroup,
        peerTransportId = transportId,
        peerReachedAsServer = null,
        isBlocked = false,
        isPinned = false,
        isMuted = false,
        isArchived = false,
    )
}
