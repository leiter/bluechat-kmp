package com.bluechat.testing

import com.bluechat.data.db.ChatMessageDao
import com.bluechat.data.db.ChatMessageEntity
import com.bluechat.data.db.ContactDao
import com.bluechat.data.db.ContactEntity
import com.bluechat.data.db.PendingMessageDao
import com.bluechat.data.db.PendingMessageEntity
import com.bluechat.domain.model.Conversation
import com.bluechat.domain.notification.MessageNotifier
import com.bluechat.domain.repository.AppPreferences
import com.bluechat.domain.repository.ConversationRepository
import com.bluechat.domain.repository.ThemePreference
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update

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

    override fun getMessagesForDevice(deviceId: String): Flow<List<ChatMessageEntity>> =
        rows.map { list -> list.filter { it.deviceId == deviceId }.sortedBy { it.timestamp } }

    override suspend fun insert(message: ChatMessageEntity): Long {
        val id = nextId++
        rows.update { it + message.copy(id = id) }
        return id
    }

    override suspend fun updateMessageStatus(id: Long, status: String) {
        rows.update { list -> list.map { if (it.id == id) it.copy(deliveryStatus = status) else it } }
    }

    override suspend fun updateMessageStatusByUuid(messageUuid: String, status: String, readAt: Long?) {
        rows.update { list ->
            list.map { if (it.messageUuid == messageUuid) it.copy(deliveryStatus = status, readAt = readAt) else it }
        }
    }

    override suspend fun getMessageByUuid(messageUuid: String): ChatMessageEntity? =
        rows.value.firstOrNull { it.messageUuid == messageUuid }

    override suspend fun getUnreadMessagesForDevice(deviceId: String): List<ChatMessageEntity> =
        rows.value
            .filter { it.deviceId == deviceId && !it.isFromLocalUser && it.readAt == null }
            .sortedBy { it.timestamp }

    override suspend fun markMessageAsRead(id: Long, readAt: Long) {
        rows.update { list -> list.map { if (it.id == id) it.copy(readAt = readAt) else it } }
    }

    override suspend fun deleteMessagesForDevice(deviceId: String) {
        rows.update { list -> list.filterNot { it.deviceId == deviceId } }
    }
}

class InMemoryContactDao : ContactDao {
    private val rows = MutableStateFlow<Map<String, ContactEntity>>(emptyMap())

    val all: Collection<ContactEntity> get() = rows.value.values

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

    override fun observeByTransportId(transportId: String): Flow<ContactEntity?> =
        rows.map { map -> map.values.firstOrNull { it.lastTransportId == transportId } }

    override suspend fun findById(contactId: String): ContactEntity? = rows.value[contactId]

    override fun observeAll(): Flow<List<ContactEntity>> =
        rows.map { map -> map.values.sortedByDescending { it.lastSeenAt } }

    override fun observeFavourites(): Flow<List<ContactEntity>> =
        rows.map { map -> map.values.filter { it.isFavourite }.sortedByDescending { it.lastSeenAt } }

    override suspend fun isBlocked(contactId: String): Boolean? = rows.value[contactId]?.isBlocked

    override suspend fun setFavourite(contactId: String, favourite: Boolean) =
        updateRow(contactId) { it.copy(isFavourite = favourite) }

    override suspend fun setBlocked(contactId: String, blocked: Boolean) =
        updateRow(contactId) { it.copy(isBlocked = blocked) }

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

    private fun forDevice(list: List<PendingMessageEntity>, deviceId: String) =
        list.filter { it.deviceId == deviceId }.sortedBy { it.createdAt }

    override fun getPendingMessagesForDevice(deviceId: String): Flow<List<PendingMessageEntity>> =
        rows.map { forDevice(it, deviceId) }

    override suspend fun getPendingMessagesForDeviceOnce(deviceId: String): List<PendingMessageEntity> =
        forDevice(rows.value, deviceId)

    override fun getPendingCountForDevice(deviceId: String): Flow<Int> =
        rows.map { list -> list.count { it.deviceId == deviceId } }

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

    override suspend fun deleteAllForDevice(deviceId: String) {
        rows.update { list -> list.filterNot { it.deviceId == deviceId } }
    }
}

/**
 * Only the conversation flags the message path reads (muted). The real repository derives
 * its list from a summary SQL join that is out of scope for an in-memory stand-in.
 */
class InMemoryConversationFlags : ConversationRepository {
    private val muted = mutableSetOf<String>()

    override fun observeAll(): Flow<List<Conversation>> = flowOf(emptyList())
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
    override val localPeerId: String,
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
}
