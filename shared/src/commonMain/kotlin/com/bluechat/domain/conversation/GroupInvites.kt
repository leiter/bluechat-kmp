package com.bluechat.domain.conversation

import com.bluechat.domain.repository.BlePeripheralServer
import com.bluechat.domain.repository.ConversationDirectory

/**
 * Telling members about the groups this phone hosts (M4 §4.5).
 *
 * Two moments, because either alone leaves a group nobody can use:
 * - [announceTo] when a peer connects, for a group made while it was away, which is the usual
 *   case -- a group is made from a list of contacts, most of them nowhere near;
 * - [announce] when a group is made, for the members already connected, who would otherwise
 *   have to disconnect and come back before they heard of a group made with them standing
 *   there (found on the devices).
 */
class GroupInvites(
    private val server: BlePeripheralServer,
    private val conversations: ConversationDirectory,
) {
    /** Tells every member of a group we host about it. Whoever is away is told on connecting. */
    suspend fun announce(conversationId: String) {
        val group = conversations.groupsWeHost().firstOrNull { it.conversationId == conversationId } ?: return
        for (member in group.members) {
            runCatching { invite(member, group.conversationId, group.title, group.members) }
        }
    }

    /** Tells one peer about every group of ours it is in. */
    suspend fun announceTo(peerId: String) {
        for (group in conversations.groupsWeHost()) {
            if (peerId !in group.members) continue
            runCatching { invite(peerId, group.conversationId, group.title, group.members) }
        }
    }

    private suspend fun invite(peerId: String, conversationId: String, title: String?, members: List<String>) {
        server.sendGroupInvite(
            peerId = peerId,
            conversationId = conversationId,
            title = title,
            // Everyone but the one being told; it adds the host at the other end.
            members = members.filterNot { it == peerId },
        )
    }
}
