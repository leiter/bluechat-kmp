package com.bluechat.presentation.backup

import com.bluechat.domain.backup.BundleKind

/** A file the person has chosen to import, before they have given its passphrase. */
data class ChosenFile(
    val bytes: ByteArray,
    val kind: BundleKind,
    val createdAt: Long,
) {
    // ByteArray makes the generated equals identity-based, which would make the state
    // compare unequal on every recomposition. Compared by what identifies the choice.
    override fun equals(other: Any?): Boolean =
        this === other || (other is ChosenFile && kind == other.kind && createdAt == other.createdAt &&
            bytes.size == other.bytes.size)

    override fun hashCode(): Int = 31 * (31 * kind.hashCode() + createdAt.hashCode()) + bytes.size
}

data class BackupUiState(
    /** False once this phone has an identity or a history: an import would have to merge. */
    val canImport: Boolean = false,
    val kind: BundleKind = BundleKind.Full,
    val passphrase: String = "",
    val confirmation: String = "",
    val importPassphrase: String = "",
    val chosen: ChosenFile? = null,
    /** An export or an import is running. The key derivation alone takes seconds. */
    val busy: Boolean = false,
    val notice: String? = null,
    val error: String? = null,
    /**
     * An export has been written in this session. Removing the identity is offered only then
     * (design §6.3): otherwise the offer is a way to lose a key with no copy of it anywhere.
     */
    val exported: Boolean = false,
    val confirmingRemoval: Boolean = false,
) {
    /** Both fields filled, long enough, and matching: a typo here cannot be recovered from. */
    val canExport: Boolean
        get() = !busy && passphrase.length >= MINIMUM_PASSPHRASE && passphrase == confirmation

    val passphraseTooShort: Boolean get() = passphrase.isNotEmpty() && passphrase.length < MINIMUM_PASSPHRASE

    val confirmationMismatch: Boolean get() = confirmation.isNotEmpty() && confirmation != passphrase

    companion object {
        const val MINIMUM_PASSPHRASE = 12
    }
}
