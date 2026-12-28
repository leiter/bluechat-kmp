package com.bluechat.data.backup

import com.bluechat.data.db.ChatMessageEntity
import com.bluechat.data.db.ContactEntity
import com.bluechat.data.db.ConversationDao
import com.bluechat.data.db.ConversationEntity
import com.bluechat.data.db.ConversationMemberEntity
import com.bluechat.data.db.ConversationSummaryRow
import com.bluechat.data.db.GroupCatchUpRow
import com.bluechat.domain.identity.IdentityKeyStore
import com.bluechat.domain.repository.AppPreferences
import com.bluechat.domain.repository.ThemePreference
import com.bluechat.testing.InMemoryChatMessageDao
import com.bluechat.testing.InMemoryContactDao
import com.bluechat.testing.InMemoryGroupReadDao
import com.bluechat.testing.InMemoryGroupRelayDao
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf

/** One install's stores, so a test can export from one and import into another. */
class Phone(identity: ByteArray?, now: () -> Long = { 0L }) {
    val store = InMemoryIdentityKeyStore(identity)
    val prefs = InMemoryPreferences()
    val contacts = InMemoryContactDao()
    val messagesDao = InMemoryChatMessageDao()
    val conversations = RecordingConversationDao()
    val groupRelay = InMemoryGroupRelayDao()
    val groupReads = InMemoryGroupReadDao()

    val service =
        BackupServiceImpl(store, prefs, contacts, messagesDao, conversations, groupRelay, groupReads, now)

    /** M4: a host's relay state, which §6.3 must clear along with the history. */
    suspend fun seedRelayState() {
        groupRelay.keep(
            com.bluechat.data.db.GroupRelayEntity(
                conversationId = "group-1",
                senderId = "anna",
                messageUuid = "m-1",
                sentAt = 1L,
                envelope = "{}",
            )
        )
        groupReads.keep(
            com.bluechat.data.db.GroupReadEntity(
                conversationId = "group-1",
                messageUuid = "m-1",
                readerId = "bob",
            )
        )
    }

    /** One contact, one conversation, one membership and one message: enough to tell a Full bundle from an Identity one. */
    suspend fun seedHistory() {
        contacts.upsertAll(
            listOf(
                ContactEntity(
                    contactId = "bob", announcedName = "Bob", nickname = "Bobby",
                    lastTransportId = "AA:01", firstSeenAt = 1, lastSeenAt = 2,
                    isFavourite = true, isBlocked = false,
                ),
            ),
        )
        conversations.insertConversation(ConversationEntity(conversationId = "bob"))
        conversations.insertMembers(listOf(ConversationMemberEntity("topic-1", "bob")))
        messagesDao.insert(
            ChatMessageEntity(
                conversationId = "bob", message = "hello", isFromLocalUser = true,
                timestamp = 10, messageUuid = "u-1",
            ),
        )
    }
}

class InMemoryIdentityKeyStore(private var key: ByteArray?) : IdentityKeyStore {
    override fun load(): ByteArray? = key
    override fun save(privateKey: ByteArray) {
        key = privateKey
    }

    override fun clear() {
        key = null
    }
}

class InMemoryPreferences(name: String = "Alice") : AppPreferences {
    override val displayName = MutableStateFlow(name)
    override val themePreference: Flow<ThemePreference> = flowOf(ThemePreference.System)
    override suspend fun setDisplayName(name: String) {
        displayName.value = name
    }

    override suspend fun setThemePreference(theme: ThemePreference) = Unit
}

/**
 * Only the handful of rows a backup reads and writes. Everything else throws rather than
 * returning a plausible empty value: a backup test that silently exercised an unimplemented
 * path would prove nothing.
 */
class RecordingConversationDao : ConversationDao {
    val conversations = mutableListOf<ConversationEntity>()
    val members = mutableListOf<ConversationMemberEntity>()

    override suspend fun deleteAllConversations() = conversations.clear()
    override suspend fun deleteAllMembers() = members.clear()
    override suspend fun deleteAllPending() = Unit

    override suspend fun allConversations(): List<ConversationEntity> = conversations.toList()
    override suspend fun allMembers(): List<ConversationMemberEntity> = members.toList()

    override suspend fun insertConversation(conversation: ConversationEntity): Long {
        conversations += conversation
        return conversations.size.toLong()
    }

    override suspend fun insertMembers(members: List<ConversationMemberEntity>) {
        this.members += members
    }

    override suspend fun find(conversationId: String): ConversationEntity? =
        conversations.firstOrNull { it.conversationId == conversationId }

    override fun observeSummaries(): Flow<List<ConversationSummaryRow>> = unsupported()
    override fun observeTotalUnread(): Flow<Int> = unsupported()
    override suspend fun markConversationRead(conversationId: String, readAt: Long) = unsupported()
    override suspend fun setPinned(conversationId: String, pinned: Boolean) = unsupported()
    override suspend fun setMuted(conversationId: String, muted: Boolean) = unsupported()
    override suspend fun setArchived(conversationId: String, archived: Boolean) = unsupported()
    override suspend fun deleteFlags(conversationId: String) = unsupported()
    override suspend fun deleteMessages(conversationId: String) = unsupported()
    override suspend fun deletePending(conversationId: String) = unsupported()
    override suspend fun deleteMembers(conversationId: String) = unsupported()
    override suspend fun advanceSyncedUpTo(conversationId: String, sentAt: Long) = Unit

    override suspend fun groupsToCatchUpOn(localPeerId: String): List<GroupCatchUpRow> = emptyList()
    override suspend fun topicsWeOwnWith(localPeerId: String, peerId: String): List<ConversationEntity> =
        emptyList()

    override suspend fun nameTopicOwnedBy(conversationId: String, ownerId: String, title: String?): Int = 0

    override suspend fun deleteMember(conversationId: String, contactId: String) = Unit

    override suspend fun markLeft(conversationId: String, at: Long): Int = 0

    override suspend fun leftAt(conversationId: String): Long? = null

    override suspend fun countGroupsWeHost(conversationId: String, localPeerId: String): Int = 0

    override suspend fun groupsWeHost(localPeerId: String): List<ConversationEntity> = emptyList()

    override suspend fun membersOf(conversationId: String): List<String> = unsupported()

    private fun unsupported(): Nothing = throw NotImplementedError("a backup does not use this")
}
