package com.bluechat.presentation.chat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.bluechat.domain.interaction.Choice
import com.bluechat.domain.interaction.VoteState
import com.bluechat.presentation.a11y.describeVote

/**
 * One yes/no vote in the history (M6 step 1).
 *
 * Shows the question, which way each side is going, and -- when this phone has voted -- which
 * way it went, so the card answers "what did I say?" without anyone having to remember. The
 * whole card is one thing to a screen reader, because reading "Pizza tonight?", "Yes", "2",
 * "No", "1" as five items says much less than one sentence does.
 */
@Composable
fun VoteCard(
    state: VoteState,
    localPeerId: String?,
    onAnswer: ((Choice) -> Unit)?,
    onClose: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val question = state.question ?: return
    val mine = localPeerId?.let(state::choiceOf)

    Card(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp)
            .testTag("voteCard"),
    ) {
        Column(Modifier.padding(16.dp)) {
            // The sentence covers what the card *says*, and stops there: putting it on the
            // whole card cleared the buttons out of the accessibility tree, so the vote could
            // be heard and not answered (defect #44, found on a device).
            Column(
                Modifier.clearAndSetSemantics { contentDescription = describeVote(state, mine) }
            ) {
                Text(
                    text = question,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = tally(state),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 4.dp),
                )
                if (state.isClosed) {
                    Text(
                        text = "Closed",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                }
            }

            if (!state.isClosed && onAnswer != null) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(top = 12.dp),
                ) {
                    ChoiceButton("Yes", Icons.Outlined.Check, mine == Choice.Yes) { onAnswer(Choice.Yes) }
                    ChoiceButton("No", Icons.Outlined.Close, mine == Choice.No) { onAnswer(Choice.No) }
                    if (onClose != null && state.startedBy == localPeerId) {
                        TextButton(onClick = onClose) { Text("Close") }
                    }
                }
            }
        }
    }
}

/**
 * A filled button for the way this phone voted and an outlined one for the other, so the
 * choice is visible without colour alone carrying it.
 */
@Composable
private fun ChoiceButton(label: String, icon: androidx.compose.ui.graphics.vector.ImageVector, chosen: Boolean, onClick: () -> Unit) {
    val content: @Composable () -> Unit = {
        Icon(icon, contentDescription = null)
        Text(label, Modifier.padding(start = 6.dp))
    }
    if (chosen) {
        Button(onClick = onClick, modifier = Modifier.testTag("voteChoice")) { content() }
    } else {
        OutlinedButton(onClick = onClick, modifier = Modifier.testTag("voteChoice")) { content() }
    }
}

private fun tally(state: VoteState): String = when {
    state.voted == 0 -> "No answers yet"
    else -> "${state.yes} yes · ${state.no} no"
}
