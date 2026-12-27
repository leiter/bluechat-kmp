package com.bluechat.data.conversation

import com.bluechat.data.db.GroupReadDao
import com.bluechat.data.db.GroupReadEntity
import com.bluechat.data.db.GroupRelayDao
import com.bluechat.domain.identity.LocalIdentity
import com.bluechat.domain.model.ConversationKind
import com.bluechat.domain.repository.ConversationDirectory

/**
 * A group host's tally of who has read what (M4 §4.4 step 4).
 *
 * The host counts and tells the author a number, rather than passing the receipts on: only
 * `Envelope.Text` carries an author signature, so a relayed `ReadReceipt` would name whoever
 * relayed it says it does and could not be believed. The host is trusted to count honestly,
 * which is less than it is trusted with already -- it can drop the message instead.
 */
class GroupReadTally(
    private val reads: GroupReadDao,
    private val relay: GroupRelayDao,
    private val conversations: ConversationDirectory,
    private val identity: LocalIdentity,
) {
    /** One author's message, with the count to send it. */
    data class Owed(
        val conversationId: String,
        val messageUuid: String,
        val readers: Int,
        val members: Int,
    )

    /**
     * The counts [author] has not necessarily heard, for when its link comes up.
     *
     * A count is sent once, when the read arrives, and an author that was away at that moment
     * is never told again -- so its message kept a tally that was simply wrong. The host is
     * the one that knows, so the host repeats itself rather than the author asking: it needs
     * no new envelope, and it reuses the moment it already tells this peer which groups it is
     * in.
     *
     * Asks the same questions [record] does, per group, because the spool is searched by
     * author and knows nothing about who may hear the answer. Re-sending a count the author
     * already has costs one small envelope and writes the same numbers again.
     */
    suspend fun countsOwedTo(author: String): List<Owed> =
        reads.countsFor(author, RESEND_LIMIT).mapNotNull { row ->
            val info = conversations.find(row.conversationId) ?: return@mapNotNull null
            if (info.kind != ConversationKind.Group) return@mapNotNull null
            if (info.ownerId != identity.peerId) return@mapNotNull null
            if (author !in info.members) return@mapNotNull null
            Owed(row.conversationId, row.messageUuid, row.readers, info.members.size)
        }

    /** What a host knows after recording one read: who wrote the message, and the count. */
    data class Counted(val author: String, val readers: Int, val members: Int)

    /**
     * Records that [reader] has read [messageUuid], and returns the new count.
     *
     * Null unless the group is one we know, is a group, is one **this phone hosts**, and
     * [reader] is a member of it -- the same four questions [GroupRelayStore] asks, for the
     * same reason: a count is about a conversation, and a conversation is not public.
     *
     * [reader] is the link's own identity, never a name from the envelope.
     */
    suspend fun record(conversationId: String, messageUuid: String, reader: String): Counted? {
        val info = conversations.find(conversationId) ?: return null
        if (info.kind != ConversationKind.Group) return null
        if (info.ownerId != identity.peerId) return null
        if (reader !in info.members) return null

        val author = relay.authorOf(conversationId, messageUuid) ?: return null
        // A reader cannot acknowledge its own message, and the author is not its own audience.
        if (reader == author) return null

        reads.keep(GroupReadEntity(conversationId = conversationId, messageUuid = messageUuid, readerId = reader))
        return Counted(
            author = author,
            readers = reads.countFor(conversationId, messageUuid),
            // Everyone but the author. The host's member list leaves itself out, so with the
            // host added and the author removed the size is the same whichever of them wrote
            // it -- and that is the denominator the author should see.
            members = info.members.size,
        )
    }

    private companion object {
        /**
         * How many of an author's messages are brought up to date on one connection. A read
         * count is decoration on an old message; the recent ones are what anybody looks at.
         */
        const val RESEND_LIMIT = 50
    }
}
