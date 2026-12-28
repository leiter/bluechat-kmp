package com.bluechat.presentation.chat

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag

/**
 * Asks for the question (M6 step 1).
 *
 * A question and nothing else: no options to configure, because this kind of vote has exactly
 * two answers, and no closing time, because every device would have to agree on when it had
 * passed and the only clocks here are each author's own.
 */
@Composable
fun AskVoteDialog(onAsk: (String) -> Unit, onDismiss: () -> Unit) {
    var question by rememberSaveable { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Start a vote") },
        text = {
            OutlinedTextField(
                value = question,
                onValueChange = { question = it },
                label = { Text("Question") },
                supportingText = { Text("Everyone in this conversation can answer yes or no.") },
                singleLine = true,
                modifier = Modifier.testTag("voteQuestion"),
            )
        },
        confirmButton = {
            TextButton(
                onClick = { onAsk(question.trim()) },
                // A vote with no question is nothing to answer.
                enabled = question.isNotBlank(),
            ) { Text("Ask") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
