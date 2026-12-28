package com.bluechat.presentation.chat

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable

/**
 * Confirms leaving a group (M6).
 *
 * Asked, because it cannot be undone from here: rejoining needs the host to invite us again,
 * which is not something this phone can bring about. The wording says what survives, since the
 * usual fear about leaving a conversation is losing what was said in it.
 */
@Composable
fun LeaveGroupDialog(groupTitle: String?, onLeave: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(groupTitle?.let { "Leave $it?" } ?: "Leave this group?") },
        text = {
            Text(
                "You will stop receiving its messages and will not be able to write in it. " +
                    "What has been said stays on this phone. Only the group's host can add you " +
                    "back."
            )
        },
        confirmButton = { TextButton(onClick = onLeave) { Text("Leave") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
