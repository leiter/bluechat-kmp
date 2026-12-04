package com.bluechat.presentation.chat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

/**
 * Sits between the messages and the composer while a client chat has no link.
 *
 * It exists because there used to be no way back from here: the only control was
 * "Disconnect" on an already dropped link, and anything typed queued in the outbox, which
 * drains on reconnect — a screen away, through New chat and a scan. It is also the home for
 * the manual reconnect the auto-reconnect leaves behind: the client gives up after five
 * attempts, so an outage longer than about two minutes needs one by hand.
 *
 * It names what is waiting, so the Connect button says what it is for.
 */
@Composable
fun OfflineNotice(
    pendingMessageCount: Int,
    isConnecting: Boolean,
    onConnect: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant,
        contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .padding(start = 16.dp, end = 8.dp)
                .padding(vertical = 8.dp)
                .semantics { liveRegion = LiveRegionMode.Polite },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = if (isConnecting) "Looking for the other phone…" else "Not connected.",
                    style = MaterialTheme.typography.bodyMedium,
                )
                if (pendingMessageCount > 0) {
                    Text(
                        text = waitingMessage(pendingMessageCount),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
            if (isConnecting) {
                CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 2.dp)
            } else {
                Button(onClick = onConnect) { Text("Connect") }
            }
        }
    }
}

/** Spoken and shown as a sentence, so a screen reader does not read a bare number. */
internal fun waitingMessage(pendingMessageCount: Int): String = when (pendingMessageCount) {
    1 -> "1 message is waiting to be sent."
    else -> "$pendingMessageCount messages are waiting to be sent."
}
