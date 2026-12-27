package com.bluechat.data.backup

import com.bluechat.data.db.ChatMessageDao
import com.bluechat.data.db.ChatMessageEntity
import com.bluechat.data.db.ContactDao
import com.bluechat.data.db.ContactEntity
import com.bluechat.data.db.ConversationDao
import com.bluechat.data.db.GroupReadDao
import com.bluechat.data.db.GroupRelayDao
import com.bluechat.data.db.ConversationEntity
import com.bluechat.data.db.ConversationMemberEntity
import com.bluechat.domain.backup.BackupBody
import com.bluechat.domain.backup.BackupContact
import com.bluechat.domain.backup.BackupConversation
import com.bluechat.domain.backup.BackupIdentity
import com.bluechat.domain.backup.BackupMember
import com.bluechat.domain.backup.BackupMessage
import com.bluechat.domain.backup.BackupService
import com.bluechat.domain.backup.BundleKind
import com.bluechat.domain.backup.ImportRefusal
import com.bluechat.domain.backup.ImportResult
import com.bluechat.domain.identity.IdentityKeyStore
import com.bluechat.domain.repository.AppPreferences
import kotlinx.coroutines.flow.first
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlin.time.Clock

/**
 * [BackupService] over the database and the platform key store (M5).
 *
 * The mapping to and from [BackupBody] is written out by hand on purpose. It would be shorter
 * to serialise the Room entities, and then the file would break at the next schema bump -- the
 * one thing an export must survive, since this project recreates the database rather than
 * migrating it.
 */
@OptIn(ExperimentalEncodingApi::class)
class BackupServiceImpl(
    private val keyStore: IdentityKeyStore,
    private val preferences: AppPreferences,
    private val contacts: ContactDao,
    private val messages: ChatMessageDao,
    private val conversations: ConversationDao,
    private val groupRelay: GroupRelayDao,
    private val groupReads: GroupReadDao,
    private val now: () -> Long = { Clock.System.now().toEpochMilliseconds() },
) : BackupService {

    private val base64 = Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT)

    override suspend fun export(kind: BundleKind, passphrase: String): ByteArray {
        val privateKey = keyStore.load() ?: error("There is no identity on this phone to export.")
        val identity = BackupIdentity(
            privateKey = base64.encode(privateKey),
            displayName = preferences.displayName.first().takeIf { it.isNotBlank() },
        )
        val body = when (kind) {
            BundleKind.Identity -> BackupBody(identity = identity)
            BundleKind.Full -> BackupBody(
                identity = identity,
                contacts = contacts.getAll().map(::toBackup),
                conversations = conversations.allConversations().map(::toBackup),
                members = conversations.allMembers().map { BackupMember(it.conversationId, it.contactId) },
                messages = messages.getAll().map(::toBackup),
            )
        }
        return BackupFile.write(body, kind, passphrase, createdAt = now())
    }

    override fun suggestedFileName(): String = BackupFile.fileNameFor(day(now()))

    /**
     * Emptiness is measured by history, not by the key.
     *
     * The app mints an identity the first time anything resolves [LocalIdentity], which is
     * during startup -- so by the time anyone reaches the import screen a key always exists,
     * and requiring none would refuse every real install (found on a device, 2026-12-27).
     * A key on a phone with no contacts and no messages has never been announced to anybody,
     * so replacing it loses nothing.
     */
    override suspend fun canImport(): Boolean =
        contacts.getAll().isEmpty() && messages.getAll().isEmpty()

    override suspend fun removeIdentity() {
        // The key first: if anything below fails, this phone has at least stopped being that
        // person, which is the whole point. The leftovers only cost an install's worth of rows.
        keyStore.clear()
        messages.deleteAll()
        contacts.deleteAll()
        conversations.deleteAllMembers()
        conversations.deleteAllConversations()
        conversations.deleteAllPending()
        // M4: a host holds other people's group messages here, and they are messages like any
        // other -- removing this identity must not leave them on the phone.
        groupRelay.deleteAll()
        groupReads.deleteAll()
        preferences.setDisplayName("")
    }

    override suspend fun import(bytes: ByteArray, passphrase: String): ImportResult {
        // Checked before the passphrase is even used: refusing after a slow derivation would
        // make the app look as though the passphrase were wrong.
        if (!canImport()) return ImportResult.Refused(ImportRefusal.NotEmpty)
        val read = BackupFile.read(bytes, passphrase)
        if (read is BackupReadResult.Failed) return ImportResult.Unreadable(read.reason)
        val opened = read as BackupReadResult.Opened
        val body = opened.body

        val privateKey = runCatching { base64.decode(body.identity.privateKey) }.getOrNull()
            ?: return ImportResult.Unreadable(BackupFailure.CannotOpen)

        // The history first and the key last. If anything here fails the app is still empty of
        // an identity, so `canImport` stays true and the import can simply be tried again.
        contacts.upsertAll(body.contacts.map(::toEntity))
        for (conversation in body.conversations) conversations.insertConversation(toEntity(conversation))
        conversations.insertMembers(body.members.map { ConversationMemberEntity(it.conversationId, it.contactId) })
        messages.insertAll(body.messages.map(::toEntity))
        body.identity.displayName?.let { preferences.setDisplayName(it) }
        keyStore.save(privateKey)

        return ImportResult.Restored(opened.header.kind, body.contacts.size, body.messages.size)
    }

    /** `YYYY-MM-DD` without a date library: the file name wants a day, not a locale. */
    private fun day(epochMillis: Long): String {
        var days = epochMillis / 86_400_000L
        var year = 1970
        while (true) {
            val length = if (isLeap(year)) 366 else 365
            if (days < length) break
            days -= length
            year++
        }
        val lengths = intArrayOf(31, if (isLeap(year)) 29 else 28, 31, 30, 31, 30, 31, 31, 30, 31, 30, 31)
        var month = 0
        while (days >= lengths[month]) {
            days -= lengths[month]
            month++
        }
        return "$year-${two(month + 1)}-${two(days.toInt() + 1)}"
    }

    private fun isLeap(year: Int) = (year % 4 == 0 && year % 100 != 0) || year % 400 == 0
    private fun two(value: Int) = value.toString().padStart(2, '0')

    private fun toBackup(c: ContactEntity) = BackupContact(
        contactId = c.contactId,
        announcedName = c.announcedName,
        nickname = c.nickname,
        lastTransportId = c.lastTransportId,
        lastReachedAsServer = c.lastReachedAsServer,
        firstSeenAt = c.firstSeenAt,
        lastSeenAt = c.lastSeenAt,
        isFavourite = c.isFavourite,
        isBlocked = c.isBlocked,
        protocolVersion = c.protocolVersion,
        capabilities = c.capabilities,
    )

    private fun toEntity(c: BackupContact) = ContactEntity(
        contactId = c.contactId,
        announcedName = c.announcedName,
        nickname = c.nickname,
        lastTransportId = c.lastTransportId,
        lastReachedAsServer = c.lastReachedAsServer,
        firstSeenAt = c.firstSeenAt,
        lastSeenAt = c.lastSeenAt,
        isFavourite = c.isFavourite,
        isBlocked = c.isBlocked,
        protocolVersion = c.protocolVersion,
        capabilities = c.capabilities,
    )

    private fun toBackup(c: ConversationEntity) = BackupConversation(
        conversationId = c.conversationId,
        isPinned = c.isPinned,
        isMuted = c.isMuted,
        isArchived = c.isArchived,
        kind = c.kind,
        title = c.title,
        ownerId = c.ownerId,
        createdAt = c.createdAt,
    )

    private fun toEntity(c: BackupConversation) = ConversationEntity(
        conversationId = c.conversationId,
        isPinned = c.isPinned,
        isMuted = c.isMuted,
        isArchived = c.isArchived,
        kind = c.kind,
        title = c.title,
        ownerId = c.ownerId,
        createdAt = c.createdAt,
    )

    private fun toBackup(m: ChatMessageEntity) = BackupMessage(
        conversationId = m.conversationId,
        message = m.message,
        isFromLocalUser = m.isFromLocalUser,
        timestamp = m.timestamp,
        deliveryStatus = m.deliveryStatus,
        messageUuid = m.messageUuid,
        readAt = m.readAt,
        senderId = m.senderId,
    )

    /** `id` is left to Room: a message's identity between phones is its [BackupMessage.messageUuid]. */
    private fun toEntity(m: BackupMessage) = ChatMessageEntity(
        conversationId = m.conversationId,
        message = m.message,
        isFromLocalUser = m.isFromLocalUser,
        timestamp = m.timestamp,
        deliveryStatus = m.deliveryStatus,
        messageUuid = m.messageUuid,
        readAt = m.readAt,
        senderId = m.senderId,
    )
}
