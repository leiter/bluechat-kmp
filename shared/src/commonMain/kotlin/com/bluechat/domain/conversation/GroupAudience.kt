package com.bluechat.domain.conversation

import com.bluechat.domain.identity.LocalIdentity
import com.bluechat.domain.model.ConversationKind
import com.bluechat.domain.repository.ConversationDirectory

/**
 * Who else a group message must reach, besides the person who wrote it (M4 §4.4, D10).
 *
 * This is the whole of the relay's policy, kept out of `PeripheralServerCore`: the core knows
 * links and identities, this knows what a conversation is. The core takes it as a lambda so it
 * can be tested without a database.
 *
 * Empty -- so nothing is relayed -- unless all three hold:
 * - the conversation is known here at all,
 * - it is a [ConversationKind.Group]: a topic reaches its one other member directly, and a
 *   direct message carries no conversation id in the first place,
 * - and **this phone is its host**. Only the host relays. A member that re-sent what it
 *   received would loop, and a member is not entitled to decide who else is in the group.
 */
class GroupAudience(
    private val conversations: ConversationDirectory,
    private val identity: LocalIdentity,
) {
    suspend operator fun invoke(conversationId: String, author: String): List<String> {
        val info = conversations.find(conversationId) ?: return emptyList()
        if (info.kind != ConversationKind.Group) return emptyList()
        if (info.ownerId != identity.peerId) return emptyList()
        return info.members.filterNot { it == author }
    }
}
