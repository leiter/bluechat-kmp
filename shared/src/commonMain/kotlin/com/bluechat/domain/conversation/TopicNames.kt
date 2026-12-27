package com.bluechat.domain.conversation

import com.bluechat.domain.repository.BleController
import com.bluechat.domain.repository.BlePeripheralServer

/**
 * Telling the other person what a topic of ours is called (M4 §4.3).
 *
 * A topic's id travels on every message in it; its name travelled nowhere, so a topic somebody
 * started with you showed up as a second row labelled with their name -- indistinguishable
 * from the direct chat, which is the confusion a topic's name exists to prevent (#43).
 *
 * Both transports, unlike [GroupInvites]: a group's host is always the phone in Server Mode,
 * but a topic belongs to whoever made it, which may be the phone that dialled. Which one has a
 * link to the peer is not knowable here, so both are tried and the one with no link does
 * nothing.
 *
 * The other moment -- every connection, for a topic made while they were away -- is
 * `IncomingMessageCoordinator.nameOurTopicsWith`, beside the group invites it already sends.
 */
class TopicNames(
    private val server: BlePeripheralServer,
    private val client: BleController,
) {
    /** Tells [peerId] what a topic of ours is called, if there is a link either way. */
    suspend fun announce(peerId: String, conversationId: String, title: String?) {
        if (title == null) return
        runCatching { server.sendConversationUpdate(peerId, conversationId, title) }
        runCatching { client.sendConversationUpdate(conversationId, title) }
    }
}
