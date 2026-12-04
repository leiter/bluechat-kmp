package com.bluechat.presentation.chat

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.bluechat.domain.model.ConnectionState
import com.bluechat.presentation.components.BackButton
import com.bluechat.presentation.components.ConnectionStatus
import com.bluechat.presentation.components.SignalStrengthIndicator
import com.bluechat.util.SignalStrength

/**
 * Who the chat is with, and under the name whether they are reachable: "● Connected ▂▄▆".
 * The status is written out, not just a coloured dot.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatTopBar(
    title: String,
    connectionState: ConnectionState,
    signalStrength: SignalStrength,
    /**
     * True only while there is a link of ours to drop. Leaving then says "Disconnect"; with
     * nothing connected the slot is an ordinary back arrow, which on iOS is the only way back.
     */
    canDisconnect: Boolean,
    onDisconnect: () -> Unit,
    onBack: () -> Unit,
) {
    TopAppBar(
        title = {
            Column {
                Text(
                    text = title,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.semantics { heading() },
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    ConnectionStatus(connectionState)
                    if (connectionState == ConnectionState.Connected && signalStrength != SignalStrength.None) {
                        Spacer(Modifier.width(8.dp))
                        SignalStrengthIndicator(signalStrength)
                    }
                }
            }
        },
        navigationIcon = {
            // Leaving a *connected* client chat drops the link, so the button says so rather
            // than looking like a harmless back arrow. With nothing to drop it is a back
            // arrow, because that is all it does -- offering "Disconnect" to someone already
            // disconnected was a no-op dressed as a destructive action.
            if (canDisconnect) {
                TextButton(onClick = onDisconnect) { Text("Disconnect") }
            } else {
                BackButton(onClick = onBack)
            }
        },
    )
}
