package com.bluechat.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

@Dao
interface ConversationDao {

    /**
     * The chat list, driven by the messages rather than by a conversations table.
     *
     * A conversation exists because it has messages in it -- there is no separate create step
     * to forget, and no way for the list to disagree with the history it summarises. The
     * `conversations` row is LEFT JOINed because it only exists once a flag has been set, and
     * `contacts` is LEFT JOINed because the `broadcast` thread has no contact and a peer may
     * not have announced an identity yet.
     *
     * `readAt` carries two meanings in `chat_messages` depending on direction: on an outbound
     * message it is when the *peer* read it (a read receipt), on an inbound one it is when *we*
     * did. The `isFromLocalUser = 0` guard is what keeps the unread count on the inbound side
     * and stops our own delivered messages counting as unread to us.
     *
     * Pinned first, then most recent. Archived conversations are included here and filtered
     * above, so one query serves both the main list and an archive view.
     */
    @Query(
        """
        SELECT
            ids.conversationId AS conversationId,
            -- An empty topic or group is ordered by when it was made, having no message to be
            -- ordered by. COALESCE throughout: every aggregate below is over *no* rows for one
            -- of those, and a null would not fit the non-null column it is read into.
            COALESCE(MAX(m.timestamp), v.createdAt, 0) AS lastMessageAt,
            (
                SELECT message FROM chat_messages
                WHERE conversationId = ids.conversationId ORDER BY timestamp DESC, id DESC LIMIT 1
            ) AS preview,
            COALESCE((
                SELECT isFromLocalUser FROM chat_messages
                WHERE conversationId = ids.conversationId ORDER BY timestamp DESC, id DESC LIMIT 1
            ), 0) AS previewIsFromLocalUser,
            COALESCE(SUM(CASE WHEN m.isFromLocalUser = 0 AND m.readAt IS NULL THEN 1 ELSE 0 END), 0) AS unreadCount,
            c.contactId AS contactId,
            c.announcedName AS announcedName,
            c.nickname AS nickname,
            c.lastTransportId AS peerTransportId,
            c.lastReachedAsServer AS peerReachedAsServer,
            c.isBlocked AS isBlocked,
            COALESCE(v.isPinned, 0) AS isPinned,
            COALESCE(v.isMuted, 0) AS isMuted,
            COALESCE(v.isArchived, 0) AS isArchived,
            v.kind AS kind,
            v.title AS title,
            v.ownerId AS ownerId
        -- M4 §4.5: a topic or group exists because it was *made*, not because somebody has
        -- spoken in it, so the list is every conversation that has a message plus every one
        -- with a row of its own. Without this a group you just created is invisible until the
        -- first message arrives -- and so is any way of opening it to send one.
        -- A direct chat is deliberately not included: its row is created lazily by a flag, and
        -- muting someone you have never exchanged a word with should not conjure a thread.
        FROM (
            SELECT DISTINCT conversationId FROM chat_messages
            UNION
            SELECT conversationId FROM conversations WHERE kind IN ('Topic', 'Group')
        ) ids
        LEFT JOIN chat_messages m ON m.conversationId = ids.conversationId
        LEFT JOIN conversations v ON v.conversationId = ids.conversationId
        -- A direct chat's id is the contact's id. A topic's contact is its one other member
        -- (M2), looked up in a subquery so a member list can never multiply the rows summed
        -- above. A group has no single contact.
        LEFT JOIN contacts c ON c.contactId = CASE
            WHEN v.kind = 'Topic' THEN (
                SELECT contactId FROM conversation_members
                WHERE conversationId = ids.conversationId LIMIT 1
            )
            -- M4: a group is reached through its host, so that is the contact whose address
            -- matters. For a group of our own the host is us, we are in nobody's contacts, and
            -- the join finds nothing -- which is right: a host dials no one.
            WHEN v.kind = 'Group' THEN v.ownerId
            ELSE ids.conversationId
        END
        GROUP BY ids.conversationId
        ORDER BY isPinned DESC, lastMessageAt DESC
        """
    )
    fun observeSummaries(): Flow<List<ConversationSummaryRow>>

    @Query("SELECT COUNT(*) FROM chat_messages WHERE isFromLocalUser = 0 AND readAt IS NULL")
    fun observeTotalUnread(): Flow<Int>

    /**
     * Marks every inbound message in a conversation as read.
     *
     * One statement rather than a loop, because this runs when a screen becomes visible and
     * there may be a backlog. It does not send read receipts: the caller owns that, since only
     * it knows which transport the peer is on.
     */
    @Query(
        """
        UPDATE chat_messages SET readAt = :readAt
        WHERE conversationId = :conversationId AND isFromLocalUser = 0 AND readAt IS NULL
        """
    )
    suspend fun markConversationRead(conversationId: String, readAt: Long)

    // The flag writes below each create the row if it is missing, so callers never have to
    // know whether this conversation has been given one yet.

    @Query(
        """
        INSERT INTO conversations (conversationId, isPinned, isMuted, isArchived)
        VALUES (:conversationId, :pinned, 0, 0)
        ON CONFLICT(conversationId) DO UPDATE SET isPinned = :pinned
        """
    )
    suspend fun setPinned(conversationId: String, pinned: Boolean)

    @Query(
        """
        INSERT INTO conversations (conversationId, isPinned, isMuted, isArchived)
        VALUES (:conversationId, 0, :muted, 0)
        ON CONFLICT(conversationId) DO UPDATE SET isMuted = :muted
        """
    )
    suspend fun setMuted(conversationId: String, muted: Boolean)

    @Query(
        """
        INSERT INTO conversations (conversationId, isPinned, isMuted, isArchived)
        VALUES (:conversationId, 0, 0, :archived)
        ON CONFLICT(conversationId) DO UPDATE SET isArchived = :archived
        """
    )
    suspend fun setArchived(conversationId: String, archived: Boolean)

    @Query("SELECT * FROM conversations WHERE conversationId = :conversationId LIMIT 1")
    suspend fun find(conversationId: String): ConversationEntity?

    @Query("DELETE FROM conversations WHERE conversationId = :conversationId")
    suspend fun deleteFlags(conversationId: String)

    @Query("DELETE FROM chat_messages WHERE conversationId = :conversationId")
    suspend fun deleteMessages(conversationId: String)

    @Query("DELETE FROM pending_messages WHERE conversationId = :conversationId")
    suspend fun deletePending(conversationId: String)

    @Query("DELETE FROM conversation_members WHERE conversationId = :conversationId")
    suspend fun deleteMembers(conversationId: String)

    @Query("""
        DELETE FROM conversation_members
        WHERE conversationId = :conversationId AND contactId = :contactId
    """)
    suspend fun deleteMember(conversationId: String, contactId: String)

    /**
     * Records that *we* have left [conversationId] (M6), keeping its history.
     *
     * Only a group, and only one we have not already left: leaving twice would move the
     * timestamp, and `leftAt` is when we went, not when we last said so. A host leaving its own
     * group is refused here as well -- see `GroupDeparture` for why that is not this door's
     * decision to make quietly.
     */
    @Query("""
        UPDATE conversations SET leftAt = :at
        WHERE conversationId = :conversationId AND kind = 'Group' AND leftAt IS NULL
    """)
    suspend fun markLeft(conversationId: String, at: Long): Int

    @Query("SELECT leftAt FROM conversations WHERE conversationId = :conversationId")
    suspend fun leftAt(conversationId: String): Long?

    /**
     * Removes [contactId] from a group **we host**, in one transaction with the host check, so
     * a member cannot evict another by naming a group it does not own.
     *
     * Returns false if this is not a group of ours, which is the same shape as
     * [addMembersToGroupWeHost]: the two doors into a group's membership are guarded alike.
     */
    @Transaction
    suspend fun removeMemberFromGroupWeHost(
        conversationId: String,
        localPeerId: String,
        contactId: String,
    ): Boolean {
        if (countGroupsWeHost(conversationId, localPeerId) == 0) return false
        deleteMember(conversationId, contactId)
        return true
    }

    // --- M2: topics and groups ------------------------------------------------------------

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertConversation(conversation: ConversationEntity): Long

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertMembers(members: List<ConversationMemberEntity>)

    @Query("SELECT contactId FROM conversation_members WHERE conversationId = :conversationId")
    suspend fun membersOf(conversationId: String): List<String>

    /**
     * Moves the catch-up watermark (M4, D3) forward to [sentAt], and never back: a message that
     * arrives late must not make the host repeat everything after it.
     *
     * Does nothing if there is no row yet; a group always has one, created when it is learned.
     */
    @Query(
        """
        UPDATE conversations SET syncedUpTo = :sentAt
        WHERE conversationId = :conversationId AND syncedUpTo < :sentAt
        """
    )
    suspend fun advanceSyncedUpTo(conversationId: String, sentAt: Long)

    /** Every group this phone belongs to but does not host, with how far it has caught up. */
    @Query(
        """
        SELECT conversationId, ownerId, syncedUpTo FROM conversations
        WHERE kind = 'Group' AND ownerId IS NOT NULL AND ownerId != :localPeerId
        """
    )
    suspend fun groupsToCatchUpOn(localPeerId: String): List<GroupCatchUpRow>

    /**
     * M4 §4.3: adds [members] to a group **we host**, and says whether we host it.
     *
     * The guard is here and not in the caller for the same reason `nameTopicOwnedBy` has one:
     * only an owner changes a conversation, and a rule that matters is better kept where the
     * write happens than where somebody remembers to ask. Membership only ever grows --
     * `insertMembers` ignores a conflict, so adding somebody twice is not an error, and nobody
     * is removed (leaving is M6).
     */
    @Transaction
    suspend fun addMembersToGroupWeHost(
        conversationId: String,
        localPeerId: String,
        members: List<String>,
        /** When they joined (M6): what the catch-up clamp is measured against. */
        joinedAt: Long,
    ): Boolean {
        if (countGroupsWeHost(conversationId, localPeerId) == 0) return false
        insertMembers(members.map { ConversationMemberEntity(conversationId, it, joinedAt) })
        return true
    }

    @Query("""
        SELECT COUNT(*) FROM conversations
        WHERE conversationId = :conversationId AND kind = 'Group' AND ownerId = :localPeerId
    """)
    suspend fun countGroupsWeHost(conversationId: String, localPeerId: String): Int

    /** M4 §4.5: every group this phone hosts, to tell its members about. */
    @Query("SELECT * FROM conversations WHERE kind = 'Group' AND ownerId = :localPeerId")
    suspend fun groupsWeHost(localPeerId: String): List<ConversationEntity>

    /**
     * M4 §4.3: every topic **we** own that [peerId] is in, to tell it what they are called.
     *
     * Ours alone: a topic somebody else owns is theirs to name, and we would only be telling
     * them what they already told us.
     */
    @Query(
        """
        SELECT v.* FROM conversations v
        JOIN conversation_members m ON m.conversationId = v.conversationId
        WHERE v.kind = 'Topic' AND v.ownerId = :localPeerId AND m.contactId = :peerId
        """
    )
    suspend fun topicsWeOwnWith(localPeerId: String, peerId: String): List<ConversationEntity>

    /**
     * M4 §4.3: sets a topic's title, but only for a topic [ownerId] actually owns.
     *
     * The guard is the whole point: an update names the sender's own conversation, so a peer
     * cannot rename one of ours, and the owner of a known topic never changes.
     */
    @Query(
        "UPDATE conversations SET title = :title WHERE conversationId = :conversationId AND kind = 'Topic' AND ownerId = :ownerId"
    )
    suspend fun nameTopicOwnedBy(conversationId: String, ownerId: String, title: String?): Int

    /**
     * M4 §4.5: records a group a host has told us we are in, or widens one we already know.
     *
     * The conversation row is inserted only if it is new (the host of a known group therefore
     * never changes, so a second peer cannot take one over), while the members are always
     * added, because a host may enrol somebody after we joined. Nobody is ever removed here: a
     * member leaving is M6's business, and dropping one on the strength of a single message
     * would lose us everything they had already said.
     */
    @Transaction
    suspend fun rememberGroup(conversation: ConversationEntity, members: List<String>) {
        insertConversation(conversation)
        insertMembers(members.map { ConversationMemberEntity(conversation.conversationId, it) })
    }

    /** A topic or group with its members, both or neither. Keeps an existing one as it is. */
    @Transaction
    suspend fun create(conversation: ConversationEntity, members: List<String>) {
        if (insertConversation(conversation) == -1L) return
        // `joinedAt = 0`, deliberately, not the group's `createdAt`: these members were in it
        // from the beginning, so there is nothing to withhold -- and comparing our `createdAt`
        // against an author's `sentAt` would withhold a message from a founding member whose
        // clock happens to run behind ours. Zero cannot do that.
        insertMembers(members.map { ConversationMemberEntity(conversation.conversationId, it, joinedAt = 0) })
    }

    /**
     * Removes a conversation completely: its messages, anything still queued to send, and its
     * flags.
     *
     * One transaction, because a half-deleted conversation is worse than either outcome -- the
     * list is derived from the messages, so deleting those but not the outbox would leave a
     * conversation that has vanished from the UI while still trying to transmit.
     *
     * The *contact* is deliberately untouched, mirroring B3's delete, which keeps the messages.
     * Each one removes only what the user pointed at.
     */
    @Transaction
    suspend fun deleteConversation(conversationId: String) {
        deleteMessages(conversationId)
        deletePending(conversationId)
        deleteMembers(conversationId)
        deleteFlags(conversationId)
    }

    /** Every conversation row and every membership, for an export (M5). */
    @Query("SELECT * FROM conversations ORDER BY conversationId")
    suspend fun allConversations(): List<ConversationEntity>

    @Query("SELECT * FROM conversation_members ORDER BY conversationId, contactId")
    suspend fun allMembers(): List<ConversationMemberEntity>

    // Only "Remove this identity from this phone" (design §6.3) empties these.
    @Query("DELETE FROM conversations")
    suspend fun deleteAllConversations()

    @Query("DELETE FROM conversation_members")
    suspend fun deleteAllMembers()

    @Query("DELETE FROM pending_messages")
    suspend fun deleteAllPending()
}
