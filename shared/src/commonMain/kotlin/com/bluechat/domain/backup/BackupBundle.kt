package com.bluechat.domain.backup

import kotlinx.serialization.Serializable

/** What an export carries (M5, design §6.1). */
enum class BundleKind {
    /** The key pair and the display name: you are still you, your history stays behind. */
    Identity,

    /** The identity, plus contacts, conversations, members and messages. */
    Full,
}

/**
 * An export's contents, versioned and shaped on its own terms.
 *
 * Deliberately *not* the Room entities. The database is wiped and recreated on every schema
 * bump (the project's no-migrations rule), so an export tied to it would expire with the next
 * bump -- and these files are meant to outlive exactly that. Mapping to and from this shape is
 * the price of an export that still reads next month, and of one written on Android reading on
 * iOS. [version] moves only when this shape changes, never when the schema does.
 */
@Serializable
data class BackupBody(
    val version: Int = CURRENT_VERSION,
    val identity: BackupIdentity,
    val contacts: List<BackupContact> = emptyList(),
    val conversations: List<BackupConversation> = emptyList(),
    val members: List<BackupMember> = emptyList(),
    val messages: List<BackupMessage> = emptyList(),
) {
    companion object {
        const val CURRENT_VERSION = 1
    }
}

/** [privateKey] is base64url, as peer ids are; it is the whole secret the file exists to move. */
@Serializable
data class BackupIdentity(val privateKey: String, val displayName: String? = null)

@Serializable
data class BackupContact(
    val contactId: String,
    val announcedName: String? = null,
    val nickname: String? = null,
    val lastTransportId: String = "",
    val lastReachedAsServer: Boolean? = null,
    val firstSeenAt: Long = 0,
    val lastSeenAt: Long = 0,
    val isFavourite: Boolean = false,
    val isBlocked: Boolean = false,
    val protocolVersion: Int? = null,
    val capabilities: String? = null,
)

@Serializable
data class BackupConversation(
    val conversationId: String,
    val isPinned: Boolean = false,
    val isMuted: Boolean = false,
    val isArchived: Boolean = false,
    val kind: String = "Direct",
    val title: String? = null,
    val ownerId: String? = null,
    val createdAt: Long = 0,
)

@Serializable
data class BackupMember(val conversationId: String, val contactId: String)

@Serializable
data class BackupMessage(
    val conversationId: String,
    val message: String,
    val isFromLocalUser: Boolean,
    val timestamp: Long,
    val deliveryStatus: String = "Sent",
    val messageUuid: String = "",
    val readAt: Long? = null,
    val senderId: String? = null,
)
