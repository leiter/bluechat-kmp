package com.bluechat.presentation.contacts

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.bluechat.domain.model.Contact

/** A local nickname; empty falls back to the name the peer announced. */
@Composable
fun RenameDialog(
    contact: Contact,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    var text by remember { mutableStateOf(contact.nickname ?: "") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Rename ${contact.displayName}") },
        text = {
            Column {
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    label = { Text("Name") },
                    singleLine = true,
                    // Read out with the field, so the fallback is known before typing.
                    supportingText = {
                        Text(
                            contact.announcedName?.takeIf { it.isNotBlank() }
                                ?.let { "Leave empty to use “$it”, the name they chose." }
                                ?: "They have not told us a name yet.",
                        )
                    },
                )
                Spacer(Modifier.height(4.dp))
            }
        },
        confirmButton = { TextButton(onClick = { onConfirm(text) }) { Text("Save") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
fun DeleteContactDialog(contact: Contact, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Delete ${contact.displayName}?") },
        // Say what is *not* deleted. Someone tidying a contact list should not have to guess
        // whether they are about to lose the conversation too.
        text = { Text("The contact is removed. Your chat history with them is kept.") },
        confirmButton = {
            TextButton(onClick = onConfirm) { Text("Delete", color = MaterialTheme.colorScheme.error) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/**
 * M3: the two fingerprints to compare with the person, side by side (design §5.4). On their
 * phone the same two lines appear, swapped. A contact on a build before M3 has no key to show.
 */
@Composable
fun CompareKeysDialog(contact: Contact, ownFingerprint: String, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Keys: ${contact.displayName}") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                val theirs = contact.fingerprint
                if (theirs == null) {
                    Text(
                        "Unverified. ${contact.displayName} uses an older version of Bluechat, " +
                            "which cannot prove who it is: anyone nearby could use this name.",
                    )
                } else {
                    Fingerprint(label = "Their key", fingerprint = theirs)
                }
                Fingerprint(label = "Your key", fingerprint = ownFingerprint)
                if (theirs != null) {
                    Text(
                        "Hold the phones side by side. Their phone shows the same two keys, swapped. " +
                            "If they differ, this is not the phone you think it is.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Done") } },
    )
}

/** One labelled fingerprint, read out as one element so the digits are not split from their label. */
@Composable
private fun Fingerprint(label: String, fingerprint: String) {
    Column(Modifier.semantics(mergeDescendants = true) {}) {
        Text(label, style = MaterialTheme.typography.labelLarge)
        Text(fingerprint, style = MaterialTheme.typography.titleMedium, fontFamily = FontFamily.Monospace)
    }
}
