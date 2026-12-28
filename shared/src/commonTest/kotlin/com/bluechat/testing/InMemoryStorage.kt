package com.bluechat.testing

import com.bluechat.domain.messaging.MessageSender

import com.bluechat.data.db.ChatMessageDao
import com.bluechat.data.db.ChatMessageEntity
import com.bluechat.data.db.ContactDao
import com.bluechat.data.db.ContactEntity
import com.bluechat.data.db.PendingMessageDao
import com.bluechat.data.db.PendingMessageEntity
import com.bluechat.domain.model.Conversation
import com.bluechat.domain.model.ConversationInfo
import com.bluechat.domain.model.ConversationKind
import com.bluechat.domain.model.GroupCatchUp
import com.bluechat.domain.model.PeerProtocol
import com.bluechat.domain.notification.MessageNotifier
import com.bluechat.domain.repository.AppPreferences
import com.bluechat.domain.repository.ConversationDirectory
import com.bluechat.domain.repository.PeerDirectory
import com.bluechat.domain.repository.ConversationRepository
import com.bluechat.domain.repository.ThemePreference
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlin.uuid.Uuid

/*
 * In-memory stand-ins for the Room DAOs, used by the simulated devices in end-to-end tests.
 *
 * Unlike the per-screen fakes elsewhere in commonTest, these follow the SQL in each DAO's
 * @Query exactly (filters, ordering, which columns an UPDATE touches), so the *real*
 * repository implementations can run on top of them. No test opens a real Room database, by
 * decision (roadmap: "Seeded database fixtures", parked) -- this is the substitute.
 *
 * If a DAO query changes, the matching method here must change with it.
 */

class InMemoryChatMessageDao : ChatMessageDao {

    private val rows = MutableStateFlow<List<ChatMessageEntity>>(emptyList())
    private var nextId = 1L

    /** Every row, in insertion order. For assertions. */
    val all: List<ChatMessageEntity> get() = rows.value

    override suspend fun deleteAll() { rows.value = emptyList() }

    override fun getMessagesForConversation(conversationId: String): Flow<List<ChatMessageEntity>> =
        rows.map { list -> list.filter { it.conversationId == conversationId }.sortedBy { it.timestamp } }

    override suspend fun getAll(): List<ChatMessageEntity> = rows.value

    override suspend fun insertAll(messages: List<ChatMessageEntity>) {
        messages.forEach { insert(it) }
    }

    override suspend fun insert(message: ChatMessageEntity): Long {
        val id = nextId++
        rows.update { it + message.copy(id = id) }
        return id
    }

    override suspend fun updateMessageStatus(id: Long, status: String) {
        rows.update { list -> list.map { if (it.id == id) it.copy(deliveryStatus = status) else it } }
    }

    override suspend fun updateGroupReadCount(messageUuid: String, readers: Int, members: Int) {
        rows.update { list ->
            list.map {
                if (it.messageUuid == messageUuid) {
                    it.copy(groupReaders = readers, groupMembers = members)
                } else {
                    it
                }
            }
        }
    }

    override suspend fun updateMessageStatusByUuid(messageUuid: String, status: String, readAt: Long?) {
        rows.update { list ->
            list.map { if (it.messageUuid == messageUuid) it.copy(deliveryStatus = status, readAt = readAt) else it }
        }
    }

    override suspend fun countWithUuid(conversationId: String, messageUuid: String): Int =
        rows.value.count { it.conversationId == conversationId && it.messageUuid == messageUuid }

    override suspend fun getMessageByUuid(messageUuid: String): ChatMessageEntity? =
        rows.value.firstOrNull { it.messageUuid == messageUuid }

    override suspend fun getUnreadMessagesForConversation(conversationId: String): List<ChatMessageEntity> =
        rows.value
            .filter { it.conversationId == conversationId && !it.isFromLocalUser && it.readAt == null }
            .sortedBy { it.timestamp }

    override suspend fun markMessageAsRead(id: Long, readAt: Long) {
        rows.update { list -> list.map { if (it.id == id) it.copy(readAt = readAt) else it } }
    }

    override suspend fun deleteMessagesForConversation(conversationId: String) {
        rows.update { list -> list.filterNot { it.conversationId == conversationId } }
    }
}

class InMemoryContactDao : ContactDao {

    private val rows = MutableStateFlow<Map<String, ContactEntity>>(emptyMap())

    val all: Collection<ContactEntity> get() = rows.value.values

    override suspend fun getAll(): List<ContactEntity> = rows.value.values.sortedBy { it.contactId }

    override suspend fun deleteAll() { rows.value = emptyMap() }

    override suspend fun upsertAll(contacts: List<ContactEntity>) {
        rows.update { map -> map + contacts.associateBy { it.contactId } }
    }

    /** Same upsert as the SQL: user-owned columns are never touched, a null name keeps the old one. */
    override suspend fun setProtocol(contactId: String, protocolVersion: Int, capabilities: String) {
        rows.update { map ->
            val existing = map[contactId] ?: return@update map
            map + (contactId to existing.copy(protocolVersion = protocolVersion, capabilities = capabilities))
        }
    }

    override suspend fun touch(
        contactId: String,
        transportId: String,
        announcedName: String?,
        reachedAsServer: Boolean,
        now: Long,
    ) {
        rows.update { map ->
            val existing = map[contactId]
            val row = existing?.copy(
                lastTransportId = transportId,
                lastReachedAsServer = reachedAsServer,
                lastSeenAt = now,
                announcedName = announcedName ?: existing.announcedName,
            ) ?: ContactEntity(
                contactId = contactId,
                announcedName = announcedName,
                nickname = null,
                lastTransportId = transportId,
                lastReachedAsServer = reachedAsServer,
                firstSeenAt = now,
                lastSeenAt = now,
                isFavourite = false,
                isBlocked = false,
            )
            map + (contactId to row)
        }
    }

    override fun observeByIdOrTransportId(id: String): Flow<ContactEntity?> =
        rows.map { map ->
            map.values.firstOrNull { it.contactId == id }
                ?: map.values.firstOrNull { it.lastTransportId == id }
        }

    override suspend fun findById(contactId: String): ContactEntity? = rows.value[contactId]

    override fun observeAll(): Flow<List<ContactEntity>> =
        rows.map { map -> map.values.sortedByDescending { it.lastSeenAt } }

    override fun observeFavourites(): Flow<List<ContactEntity>> =
        rows.map { map -> map.values.filter { it.isFavourite }.sortedByDescending { it.lastSeenAt } }

    override suspend fun isBlocked(contactId: String): Boolean? = rows.value[contactId]?.isBlocked

    override suspend fun setFavourite(contactId: String, favourite: Boolean) =
        updateRow(contactId) { it.copy(isFavourite = favourite) }

    override suspend fun setBlocked(contactId: String, blocked: Boolean): Int {
        val present = rows.value.containsKey(contactId)
        updateRow(contactId) { it.copy(isBlocked = blocked) }
        return if (present) 1 else 0
    }

    override suspend fun insertIfNew(contact: ContactEntity): Long {
        if (rows.value.containsKey(contact.contactId)) return -1
        rows.update { it + (contact.contactId to contact) }
        return 1
    }

    /**
     * The same rule as `ContactDao.block`'s SQL, written a second time on purpose -- the e2e
     * tests run through this fake, so a fake that only updated an existing row would have let
     * the defect it was written for pass.
     */
    override suspend fun block(contactId: String, blocked: Boolean, now: Long) {
        if (setBlocked(contactId, blocked) == 0 && blocked) {
            insertIfNew(
                ContactEntity(
                    contactId = contactId,
                    announcedName = null,
                    nickname = null,
                    lastTransportId = contactId,
                    firstSeenAt = now,
                    lastSeenAt = now,
                    isFavourite = false,
                    isBlocked = true,
                )
            )
            setBlocked(contactId, true)
        }
    }

    override suspend fun setNickname(contactId: String, nickname: String?) =
        updateRow(contactId) { it.copy(nickname = nickname) }

    override suspend fun delete(contactId: String) {
        rows.update { it - contactId }
    }

    private fun updateRow(contactId: String, transform: (ContactEntity) -> ContactEntity) {
        rows.update { map -> map[contactId]?.let { map + (contactId to transform(it)) } ?: map }
    }
}

class InMemoryPendingMessageDao : PendingMessageDao {
    private val rows = MutableStateFlow<List<PendingMessageEntity>>(emptyList())
    private var nextId = 1L

    val all: List<PendingMessageEntity> get() = rows.value

    private fun forConversation(list: List<PendingMessageEntity>, conversationId: String) =
        list.filter { it.conversationId == conversationId }.sortedBy { it.createdAt }

    override fun getPendingMessagesForConversation(conversationId: String): Flow<List<PendingMessageEntity>> =
        rows.map { forConversation(it, conversationId) }

    override suspend fun getPendingMessagesForConversationOnce(conversationId: String): List<PendingMessageEntity> =
        forConversation(rows.value, conversationId)

    override fun getPendingCountForConversation(conversationId: String): Flow<Int> =
        rows.map { list -> list.count { it.conversationId == conversationId } }

    override suspend fun insert(message: PendingMessageEntity): Long {
        val id = nextId++
        rows.update { it + message.copy(id = id) }
        return id
    }

    override suspend fun delete(id: Long) {
        rows.update { list -> list.filterNot { it.id == id } }
    }

    override suspend fun incrementRetryCount(id: Long) {
        rows.update { list -> list.map { if (it.id == id) it.copy(retryCount = it.retryCount + 1) else it } }
    }

    override suspend fun deleteAllForConversation(conversationId: String) {
        rows.update { list -> list.filterNot { it.conversationId == conversationId } }
    }
}

/**
 * The conversation flags the message path reads (muted), and -- given the stores -- a rough
 * chat list: one row per conversation with messages, carrying what a notification reply needs
 * (the peer's address and the role it was reached in). The real repository derives the list
 * from a summary SQL join; topics are not modelled here.
 */
class InMemoryConversationFlags(
    private val chats: InMemoryChatMessageDao? = null,
    private val contacts: InMemoryContactDao? = null,
    /**
     * M4: what each conversation *is*, as the real query learns from the `conversations` table.
     * Without it every id here looked like a direct chat unless it was literally `broadcast`,
     * and anything that branches on `isGroup` or `hostId` -- `MessageSender.reply` does --
     * could not be tested at all.
     */
    private val directory: InMemoryConversationDirectory? = null,
) : ConversationRepository {
    private val muted = mutableSetOf<String>()

    override fun observeAll(): Flow<List<Conversation>> = flow {
        val chats = chats ?: return@flow emit(emptyList())
        emit(
            chats.all.map { it.conversationId }.distinct().map { id ->
                val contact = contacts?.all?.firstOrNull { it.contactId == id }
                val info = directory?.known?.get(id)
                val isGroup = id == Conversation.BROADCAST_ID || info?.kind == ConversationKind.Group
                // A group is reached through its host, as the real query's join gives it.
                val host = info?.ownerId?.takeIf { isGroup }
                val hostContact = host?.let { h -> contacts?.all?.firstOrNull { it.contactId == h } }
                Conversation(
                    conversationId = id,
                    title = info?.title ?: contact?.announcedName ?: id,
                    lastMessageAt = 0L,
                    preview = null,
                    previewIsFromLocalUser = false,
                    unreadCount = 0,
                    isGroup = isGroup,
                    hostId = host,
                    kind = info?.kind ?: if (isGroup) ConversationKind.Group else ConversationKind.Direct,
                    isKnownContact = contact != null,
                    peerTransportId = hostContact?.lastTransportId ?: contact?.lastTransportId,
                    peerReachedAsServer = hostContact?.lastReachedAsServer ?: contact?.lastReachedAsServer,
                    isBlocked = contact?.isBlocked == true,
                    isPinned = false,
                    isMuted = id in muted,
                    isArchived = false,
                )
            },
        )
    }
    override fun observeTotalUnread(): Flow<Int> = flowOf(0)
    override suspend fun markRead(conversationId: String) {}
    override suspend fun setPinned(conversationId: String, pinned: Boolean) {}
    override suspend fun setMuted(conversationId: String, muted: Boolean) {
        if (muted) this.muted += conversationId else this.muted -= conversationId
    }
    override suspend fun isMuted(conversationId: String): Boolean = conversationId in muted
    override suspend fun setArchived(conversationId: String, archived: Boolean) {}
    override suspend fun delete(conversationId: String) {}
}

class InMemoryAppPreferences(
    displayName: String,
) : AppPreferences {
    private val name = MutableStateFlow(displayName)
    private val theme = MutableStateFlow(ThemePreference.System)

    override val displayName: Flow<String> = name
    override val themePreference: Flow<ThemePreference> = theme
    override suspend fun setDisplayName(name: String) { this.name.value = name }
    override suspend fun setThemePreference(theme: ThemePreference) { this.theme.value = theme }
}

data class ShownNotification(val conversationId: String, val senderName: String, val text: String)

class RecordingMessageNotifier : MessageNotifier {
    val shown = mutableListOf<ShownNotification>()
    val cancelled = mutableListOf<String>()

    override fun showMessage(conversationId: String, senderName: String, text: String, timestamp: Long) {
        shown += ShownNotification(conversationId, senderName, text)
    }

    override fun cancel(conversationId: String) {
        cancelled += conversationId
    }

    val replies = mutableListOf<Triple<String, String, MessageSender.Outcome>>()

    override fun showReply(conversationId: String, text: String, outcome: MessageSender.Outcome) {
        replies += Triple(conversationId, text, outcome)
    }
}

/** [ConversationDirectory] as the Room implementation behaves, without a database (M2). */
/**
 * [peers] mirrors the real directory's D9 guard: a topic is refused for a peer whose build
 * cannot receive one. `null` skips the check, for tests with no contacts.
 */
class InMemoryConversationDirectory(
    private val peers: PeerDirectory? = null,
    /** Who *we* are, so a group of our own is not something to catch up on. */
    private val localPeerId: String = "local",
) : ConversationDirectory {
    val known = mutableMapOf<String, ConversationInfo>()

    override suspend fun find(conversationId: String): ConversationInfo? =
        if (conversationId == Conversation.BROADCAST_ID) {
            ConversationInfo(conversationId, ConversationKind.Group, null, null, emptyList())
        } else {
            known[conversationId]
        }

    override suspend fun createTopic(peerId: String, localPeerId: String, title: String?): ConversationInfo? {
        if (peers != null && peers.contactFor(peerId)?.supports(PeerProtocol.CONVERSATIONS) != true) return null
        return ConversationInfo(Uuid.random().toString(), ConversationKind.Topic, title, localPeerId, listOf(peerId))
            .also { known[it.conversationId] = it }
    }

    /** A topic with [peerId] that is simply there, without the suspend dance. */
    fun seedTopic(conversationId: String, peerId: String) {
        known[conversationId] = ConversationInfo(conversationId, ConversationKind.Topic, null, peerId, listOf(peerId))
    }

    override suspend fun createGroup(
        title: String?,
        members: List<String>,
        localPeerId: String,
    ): ConversationInfo? {
        if (members.isEmpty()) return null
        val id = "group-${known.size + 1}"
        seedGroup(id, hostId = localPeerId, members = members, title = title)
        return known[id]
    }

    override suspend fun removeMember(conversationId: String, memberId: String) {
        val existing = known[conversationId] ?: return
        known[conversationId] = existing.copy(members = existing.members - memberId)
    }

    private val left = mutableMapOf<String, Long>()

    /** The same rule as `ConversationDao.markLeft`: a group, and not one we had already left. */
    override suspend fun markLeft(conversationId: String): Boolean {
        val existing = known[conversationId] ?: return false
        if (existing.kind != ConversationKind.Group) return false
        if (left.containsKey(conversationId)) return false
        left[conversationId] = 1L
        return true
    }

    override suspend fun leftAt(conversationId: String): Long? = left[conversationId]

    override suspend fun addToGroup(conversationId: String, members: List<String>): ConversationInfo? {
        val existing = known[conversationId] ?: return null
        // Only a host adds to its own group -- the rule the real one keeps in SQL.
        if (existing.kind != ConversationKind.Group || existing.ownerId != localPeerId) return null
        val able = members.filter { peers == null || peers.contactFor(it)?.supports(PeerProtocol.GROUPS) == true }
        if (able.isEmpty()) return null
        return existing.copy(members = (existing.members + able).distinct())
            .also { known[conversationId] = it }
    }

    override suspend fun nameTopic(conversationId: String, ownerId: String, title: String?): Boolean {
        val clean = title?.trim()?.takeIf { it.isNotEmpty() }
        val existing = known[conversationId]
        if (existing == null) {
            known[conversationId] =
                ConversationInfo(conversationId, ConversationKind.Topic, clean, ownerId, listOf(ownerId))
            return true
        }
        // Only an owner names its own conversation.
        if (existing.kind != ConversationKind.Topic || existing.ownerId != ownerId) return false
        known[conversationId] = existing.copy(title = clean)
        return true
    }

    override suspend fun topicsWeOwnWith(peerId: String): List<ConversationInfo> =
        known.values.filter {
            it.kind == ConversationKind.Topic && it.ownerId == localPeerId && peerId in it.members
        }

    override suspend fun rememberGroup(
        conversationId: String,
        hostId: String,
        title: String?,
        members: List<String>,
    ) {
        val existing = known[conversationId]
        // The host of a group we already know never changes, and nobody is dropped.
        val everyone = ((existing?.members ?: emptyList()) + members + hostId)
            .distinct()
            .filterNot { it == localPeerId }
        known[conversationId] = ConversationInfo(
            conversationId,
            ConversationKind.Group,
            existing?.title ?: title,
            existing?.ownerId ?: hostId,
            everyone,
        )
    }

    override suspend fun groupsWeHost(): List<ConversationInfo> =
        known.values.filter { it.kind == ConversationKind.Group && it.ownerId == localPeerId }

    override suspend fun rememberTopic(conversationId: String, peerId: String) {
        known.getOrPut(conversationId) {
            ConversationInfo(conversationId, ConversationKind.Topic, null, peerId, listOf(peerId))
        }
    }

    /** A group hosted by [hostId] that this phone is a member of (M4). */
    fun seedGroup(
        conversationId: String,
        hostId: String,
        members: List<String>,
        title: String? = "Team",
    ) {
        known[conversationId] = ConversationInfo(conversationId, ConversationKind.Group, title, hostId, members)
    }

    /** How far each conversation has caught up, as [advanceCatchUp] has moved it. */
    val caughtUpTo = mutableMapOf<String, Long>()

    override suspend fun advanceCatchUp(conversationId: String, sentAt: Long) {
        val now = caughtUpTo[conversationId] ?: 0L
        if (sentAt > now) caughtUpTo[conversationId] = sentAt
    }

    override suspend fun groupsToCatchUpOn(): List<GroupCatchUp> = known.values
        .filter { it.kind == ConversationKind.Group && it.ownerId != null && it.ownerId != localPeerId }
        .map { GroupCatchUp(it.conversationId, it.ownerId!!, caughtUpTo[it.conversationId] ?: 0L) }
}
