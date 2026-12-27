package com.bluechat.presentation.backup

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.bluechat.domain.backup.BundleKind
import androidx.compose.material3.ExperimentalMaterial3Api
import com.bluechat.presentation.components.BackButton
import com.bluechat.presentation.components.SectionHeader
import com.bluechat.presentation.components.BannerTone
import com.bluechat.presentation.components.StatusBanner
import com.bluechat.util.formatTimestamp

/**
 * Moving this phone's identity, and optionally its history, to another one (M5, design §6).
 *
 * The passphrase is asked for twice when exporting. There is no way to recover from a typo:
 * nothing anywhere can open the file without it.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BackupScreen(
    state: BackupUiState,
    onKindChanged: (BundleKind) -> Unit,
    onPassphraseChanged: (String) -> Unit,
    onConfirmationChanged: (String) -> Unit,
    onImportPassphraseChanged: (String) -> Unit,
    onExport: () -> Unit,
    onChooseFile: () -> Unit,
    onImport: () -> Unit,
    onCancelImport: () -> Unit,
    onDismissMessage: () -> Unit,
    onAskToRemoveIdentity: () -> Unit,
    onConfirmRemoval: () -> Unit,
    onCancelRemoval: () -> Unit,
    onRestart: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Move to a new phone") },
                navigationIcon = { BackButton(onClick = onBack) },
            )
        },
        modifier = modifier,
    ) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()),
        ) {
            Column(Modifier.widthIn(max = 600.dp)) {
                state.error?.let { StatusBanner(message = it, tone = BannerTone.Error, onDismiss = onDismissMessage) }

                val finished = state.finished
                if (finished != null) {
                    FinishedPanel(finished, state.notice, state.canRestart, onRestart)
                    return@Column
                }

                state.notice?.let { StatusBanner(message = it, tone = BannerTone.Info, onDismiss = onDismissMessage) }

                SectionHeader("Export")
                Text(
                    "Writes an encrypted file. Anyone who has the file and the passphrase " +
                        "becomes you, so treat it like the key it contains.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp),
                )
                BundleChooser(state.kind, onKindChanged)
                PassphraseField(
                    value = state.passphrase,
                    onValueChange = onPassphraseChanged,
                    label = "Passphrase",
                    isError = state.passphraseTooShort,
                    supporting = if (state.passphraseTooShort) {
                        "At least ${BackupUiState.MINIMUM_PASSPHRASE} characters."
                    } else {
                        "Without this, the file cannot be opened. There is no reset."
                    },
                )
                PassphraseField(
                    value = state.confirmation,
                    onValueChange = onConfirmationChanged,
                    label = "Passphrase again",
                    isError = state.confirmationMismatch,
                    supporting = if (state.confirmationMismatch) "The two do not match." else null,
                    imeAction = ImeAction.Done,
                )
                Button(
                    onClick = onExport,
                    enabled = state.canExport,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                ) {
                    Text("Export…")
                }

                if (state.exported) RemovalOffer(onAskToRemoveIdentity)

                SectionHeader("Import")
                if (!state.canImport) {
                    Text(
                        "This phone already has contacts and messages. An import would have " +
                            "to merge two histories, which Bluechat does not do: a file can " +
                            "only be imported into an install that has not been used yet.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 16.dp),
                    )
                } else {
                    ImportSection(
                        state = state,
                        onChooseFile = onChooseFile,
                        onImportPassphraseChanged = onImportPassphraseChanged,
                        onImport = onImport,
                        onCancelImport = onCancelImport,
                    )
                }

                if (state.busy) {
                    Row(
                        Modifier.fillMaxWidth().padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        CircularProgressIndicator()
                        Spacer(Modifier.widthIn(min = 12.dp))
                        Text("Working… this takes a few seconds on purpose.")
                    }
                }
                Spacer(Modifier.height(24.dp))
            }
        }
        if (state.confirmingRemoval) {
            RemovalConfirmation(onConfirm = onConfirmRemoval, onCancel = onCancelRemoval)
        }
    }
}

@Composable
private fun ImportSection(
    state: BackupUiState,
    onChooseFile: () -> Unit,
    onImportPassphraseChanged: (String) -> Unit,
    onImport: () -> Unit,
    onCancelImport: () -> Unit,
) {
    val chosen = state.chosen
    if (chosen == null) {
        Text(
            "Reads a file exported from another phone, replacing this install's own key. " +
                "Only possible while it has no contacts and no messages, as now.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 16.dp),
        )
        OutlinedButton(onClick = onChooseFile, modifier = Modifier.padding(16.dp)) {
            Text("Choose a file…")
        }
        return
    }
    // What the file holds, from its header, before anyone is asked for a passphrase.
    Text(
        when (chosen.kind) {
            BundleKind.Identity -> "An identity, exported ${formatTimestamp(chosen.createdAt)}. " +
                "It will make this phone you; it carries no messages."

            BundleKind.Full -> "An identity and a history, exported ${formatTimestamp(chosen.createdAt)}."
        },
        style = MaterialTheme.typography.bodyMedium,
        modifier = Modifier.padding(horizontal = 16.dp),
    )
    PassphraseField(
        value = state.importPassphrase,
        onValueChange = onImportPassphraseChanged,
        label = "Passphrase",
        isError = false,
        supporting = null,
        imeAction = ImeAction.Done,
    )
    Row(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
        Button(onClick = onImport, enabled = !state.busy && state.importPassphrase.isNotEmpty()) {
            Text("Import")
        }
        TextButton(onClick = onCancelImport, enabled = !state.busy) { Text("Choose another") }
    }
}

@Composable
private fun BundleChooser(selected: BundleKind, onSelected: (BundleKind) -> Unit) {
    Column(Modifier.selectableGroup().padding(top = 8.dp)) {
        BundleKind.entries.forEach { kind ->
            Row(
                Modifier
                    .fillMaxWidth()
                    .selectable(
                        selected = kind == selected,
                        onClick = { onSelected(kind) },
                        role = Role.RadioButton,
                    )
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RadioButton(selected = kind == selected, onClick = null)
                Column(Modifier.padding(start = 12.dp)) {
                    Text(kind.label(), style = MaterialTheme.typography.bodyLarge)
                    Text(
                        kind.explanation(),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun PassphraseField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    isError: Boolean,
    supporting: String?,
    imeAction: ImeAction = ImeAction.Next,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(label) },
        isError = isError,
        supportingText = supporting?.let { { Text(it) } },
        singleLine = true,
        visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = imeAction),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
    )
}

private fun BundleKind.label(): String = when (this) {
    BundleKind.Identity -> "Identity only"
    BundleKind.Full -> "Identity and history"
}

private fun BundleKind.explanation(): String = when (this) {
    BundleKind.Identity -> "You stay yourself to everyone. Messages and contacts stay on this phone."
    BundleKind.Full -> "Contacts, conversations and messages come too."
}


/**
 * Design §6.3: after an export the old phone still holds the key, and nothing can stop that.
 * Shown only once an export has been written, so the offer never destroys the only copy.
 */
@Composable
private fun RemovalOffer(onAskToRemoveIdentity: () -> Unit) {
    SectionHeader("This phone still holds the key")
    Text(
        "Exporting copied your identity; it did not move it. Two phones answering as the " +
            "same person work badly -- both reply, and each sees half the conversation.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 16.dp),
    )
    OutlinedButton(
        onClick = onAskToRemoveIdentity,
        colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
        modifier = Modifier.padding(16.dp),
    ) {
        Text("Remove this identity from this phone")
    }
}

@Composable
private fun RemovalConfirmation(onConfirm: () -> Unit, onCancel: () -> Unit) {
    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text("Remove this identity?") },
        text = {
            Text(
                "This phone stops being that person. Its key, contacts, conversations and " +
                    "messages are all deleted. The only way back is the file you just " +
                    "exported -- if you cannot open that, this cannot be undone.",
            )
        },
        confirmButton = {
            TextButton(
                onClick = onConfirm,
                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
            ) {
                Text("Remove")
            }
        },
        dismissButton = { TextButton(onClick = onCancel) { Text("Keep it") } },
    )
}

/**
 * The identity on disk is no longer the one this process is running on, so nothing else on
 * this screen may be used until the app starts over.
 */
@Composable
private fun FinishedPanel(finished: Finished, notice: String?, canRestart: Boolean, onRestart: () -> Unit) {
    SectionHeader(
        when (finished) {
            Finished.Imported -> "Imported"
            Finished.Removed -> "Removed"
        },
    )
    notice?.let {
        Text(it, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(horizontal = 16.dp))
    }
    Text(
        if (canRestart) {
            "Bluechat has to start again to pick up the change: until it does, it is still " +
                "running as the identity it started with."
        } else {
            "Close Bluechat completely and open it again. Until you do, it is still running " +
                "as the identity it started with."
        },
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp),
    )
    if (canRestart) {
        Button(onClick = onRestart, modifier = Modifier.padding(16.dp)) { Text("Restart Bluechat") }
    }
}
