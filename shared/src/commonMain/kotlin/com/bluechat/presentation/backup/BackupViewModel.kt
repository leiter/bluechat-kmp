package com.bluechat.presentation.backup

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.bluechat.data.backup.BackupFailure
import com.bluechat.data.backup.BackupFile
import com.bluechat.domain.backup.BackupService
import com.bluechat.domain.backup.BundleKind
import com.bluechat.domain.backup.ImportRefusal
import com.bluechat.domain.backup.ImportResult
import com.bluechat.domain.identity.IdentityChange
import com.bluechat.domain.identity.RunningIdentity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Export and import (M5).
 *
 * The file itself is the screen's business, not this class's: Android and iOS each have their
 * own way of asking the person where a file goes, so [export] hands back bytes through
 * [onReady] and the screen gives them to the platform.
 *
 * An import or a removal replaces the key this process is running on, so both end in
 * [RunningIdentity.markReplaced], which takes the whole app over.
 */
class BackupViewModel(
    private val backups: BackupService,
    private val running: RunningIdentity,
    /** PBKDF2 at 210 000 iterations blocks for seconds; it must not do that on the main thread. */
    private val worker: CoroutineDispatcher = Dispatchers.Default,
) : ViewModel() {

    private val _state = MutableStateFlow(BackupUiState())
    val state = _state.asStateFlow()

    init {
        viewModelScope.launch { _state.update { it.copy(canImport = backups.canImport()) } }
    }

    fun setKind(kind: BundleKind) = _state.update { it.copy(kind = kind, error = null) }
    fun setPassphrase(value: String) = _state.update { it.copy(passphrase = value, error = null) }
    fun setConfirmation(value: String) = _state.update { it.copy(confirmation = value, error = null) }
    fun setImportPassphrase(value: String) = _state.update { it.copy(importPassphrase = value, error = null) }
    fun dismissMessage() = _state.update { it.copy(notice = null, error = null) }

    fun suggestedFileName(): String = backups.suggestedFileName()

    /** Builds the file and hands it to [onReady], which saves it the platform's way. */
    fun export(onReady: (name: String, bytes: ByteArray) -> Unit) {
        val current = _state.value
        if (!current.canExport) return
        _state.update { it.copy(busy = true, notice = null, error = null) }
        viewModelScope.launch {
            val result = runCatching {
                withContext(worker) { backups.export(current.kind, current.passphrase) }
            }
            result.fold(
                onSuccess = { bytes ->
                    _state.update { it.copy(busy = false) }
                    onReady(backups.suggestedFileName(), bytes)
                },
                onFailure = { cause ->
                    _state.update { it.copy(busy = false, error = cause.message ?: "The export failed.") }
                },
            )
        }
    }

    /** The platform saved the file, or the person backed out of saving it. */
    fun exportFinished(saved: Boolean) = _state.update {
        if (!saved) it else it.copy(
            passphrase = "",
            confirmation = "",
            exported = true,
            notice = "Exported. Keep the passphrase somewhere safe -- without it the file " +
                "cannot be opened, and nobody can reset it.",
        )
    }

    /**
     * A file was chosen. Its header is read now so the screen can say what the file holds
     * before asking for a passphrase; [bytes] being null means the person backed out.
     */
    fun fileChosen(bytes: ByteArray?) {
        if (bytes == null) return
        val header = BackupFile.peek(bytes)
        if (header == null) {
            _state.update { it.copy(chosen = null, error = "That is not a Bluechat export file.") }
            return
        }
        _state.update {
            it.copy(chosen = ChosenFile(bytes, header.kind, header.createdAt), importPassphrase = "", error = null)
        }
    }

    fun cancelImport() = _state.update { it.copy(chosen = null, importPassphrase = "", error = null) }

    fun import() {
        val current = _state.value
        val chosen = current.chosen ?: return
        if (current.busy || current.importPassphrase.isEmpty()) return
        _state.update { it.copy(busy = true, notice = null, error = null) }
        viewModelScope.launch {
            val result = try {
                // Before anything is written, so nothing arrives for the old identity meanwhile.
                running.goQuiet()
                withContext(worker) { backups.import(chosen.bytes, current.importPassphrase) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(busy = false, error = e.message ?: "The import failed.") }
                return@launch
            }
            _state.update { state ->
                when (result) {
                    is ImportResult.Restored -> state.copy(
                        busy = false,
                        chosen = null,
                        importPassphrase = "",
                        canImport = false,
                    )

                    is ImportResult.Refused -> state.copy(
                        busy = false,
                        canImport = false,
                        error = when (result.reason) {
                            ImportRefusal.NotEmpty ->
                                "This phone already has contacts or messages. An import would " +
                                    "have to merge two histories, which Bluechat does not do."
                        },
                    )

                    is ImportResult.Unreadable -> state.copy(busy = false, error = describe(result.reason))
                }
            }
            // Not merely a notice: this process is still signing with the key it started
            // with, so nothing else may happen until it starts over.
            if (result is ImportResult.Restored) running.markReplaced(IdentityChange.Imported, describe(result))
        }
    }

    fun askToRemoveIdentity() = _state.update { it.copy(confirmingRemoval = true) }

    fun cancelRemoval() = _state.update { it.copy(confirmingRemoval = false) }

    /** Design §6.3. Offered only after an export, so there is a copy of the key somewhere. */
    fun removeIdentity() {
        if (!_state.value.exported || _state.value.busy) return
        _state.update { it.copy(busy = true, confirmingRemoval = false, notice = null, error = null) }
        viewModelScope.launch {
            try {
                running.goQuiet()
                withContext(worker) { backups.removeIdentity() }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(busy = false, error = e.message ?: "The removal failed.") }
                return@launch
            }
            _state.update { it.copy(busy = false) }
            running.markReplaced(
                IdentityChange.Removed,
                "Removed. This phone is no longer that person, and its contacts and messages " +
                    "are gone with the key.",
            )
        }
    }

    private fun describe(result: ImportResult.Restored): String = when (result.kind) {
        BundleKind.Identity -> "Imported. This phone now uses that identity; its history stayed behind."
        BundleKind.Full -> "Imported: ${result.contacts} contacts and ${result.messages} messages."
    }

    private fun describe(reason: BackupFailure): String = when (reason) {
        // One message for both, because they are one answer: the tag did not verify.
        BackupFailure.CannotOpen -> "Wrong passphrase, or the file has been altered since it was written."
        BackupFailure.NotABackup -> "That is not a Bluechat export file."
        BackupFailure.TooNew -> "That file was written by a newer version of Bluechat."
    }
}
