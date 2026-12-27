package com.bluechat.domain.backup

/** Why an import was refused before it began. */
enum class ImportRefusal {
    /**
     * The app already holds an identity or history. Merging two histories is sync, which is
     * out of scope (design §6.2), and silently replacing someone's key would be worse.
     */
    NotEmpty,
}

sealed interface ImportResult {
    /** [contacts] and [messages] are what was written, for the confirmation the UI shows. */
    data class Restored(val kind: BundleKind, val contacts: Int, val messages: Int) : ImportResult
    data class Refused(val reason: ImportRefusal) : ImportResult
    data class Unreadable(val reason: com.bluechat.data.backup.BackupFailure) : ImportResult
}

/**
 * Moving an identity, and optionally a history, between phones (M5, design §6).
 *
 * Export writes a file the caller hands to the share sheet; import reads one back into an app
 * that has nothing of its own yet. Neither touches the radio.
 */
interface BackupService {
    /**
     * @param passphrase at least [com.bluechat.data.backup.BackupFile.MINIMUM_PASSPHRASE_LENGTH]
     *   characters; the file holds a private key.
     * @throws com.bluechat.data.backup.BackupFile.PassphraseTooShort
     */
    suspend fun export(kind: BundleKind, passphrase: String): ByteArray

    /** The name to offer for [export]'s bytes. */
    fun suggestedFileName(): String

    /** Whether an import is possible at all: an app with a history of its own refuses one. */
    suspend fun canImport(): Boolean

    suspend fun import(bytes: ByteArray, passphrase: String): ImportResult
}
