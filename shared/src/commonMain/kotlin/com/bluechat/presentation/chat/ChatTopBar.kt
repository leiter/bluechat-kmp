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
    leavesConnection: Boolean,
    onLeave: () -> Unit,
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
            // Leaving a client chat drops the link, so the button says so rather than
            // looking like a harmless back arrow.
            if (leavesConnection) {
                TextButton(onClick = onLeave) { Text("Disconnect") }
            } else {
                BackButton(onClick = onLeave)
            }
        },
    )
}
