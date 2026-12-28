package com.bluechat.presentation.chat

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.GppMaybe
import androidx.compose.material.icons.automirrored.outlined.Logout
import androidx.compose.material.icons.outlined.HowToVote
import androidx.compose.material.icons.outlined.PersonAdd
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.VerifiedUser
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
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
import com.bluechat.presentation.a11y.peerIdentityLabel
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
    /** M3: said in words beside the status, never colour alone; nothing when unknown. */
    peerIdentity: PeerIdentity? = null,
    /**
     * M4 §4.3: adds people to the group on screen. Null unless this phone hosts it -- only the
     * owner of a conversation changes it, so for anybody else there is no action to show.
     */
    onAddMembers: (() -> Unit)? = null,
    /** M6 §7: asks a yes/no question here. Null where votes cannot be started. */
    onStartVote: (() -> Unit)? = null,
    /** M6: leaves this group. Null unless it is a group we are a member of. */
    onLeaveGroup: (() -> Unit)? = null,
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
                    // Only while there *is* a link: the badge describes the connection, and
                    // "Not connected · Encrypted" claimed a protected channel where there was
                    // no channel at all (device session 2026-12-26). Connected, it is sound --
                    // between two builds that announce `sealed` a link is sealed or refused.
                    if (peerIdentity != null && connectionState == ConnectionState.Connected) {
                        Spacer(Modifier.width(8.dp))
                        PeerIdentityLabel(peerIdentity)
                    }
                }
            }
        },
        actions = {
            onStartVote?.let {
                IconButton(onClick = it) {
                    Icon(Icons.Outlined.HowToVote, contentDescription = "Start a vote")
                }
            }
            onLeaveGroup?.let {
                IconButton(onClick = it) {
                    Icon(Icons.AutoMirrored.Outlined.Logout, contentDescription = "Leave group")
                }
            }
            onAddMembers?.let {
                IconButton(onClick = it) {
                    Icon(Icons.Outlined.PersonAdd, contentDescription = "Add people")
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

/** "Verified" with a shield, or "Unverified" with a warning sign; the icon is decoration. */
@Composable
private fun PeerIdentityLabel(identity: PeerIdentity) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(
            imageVector = when (identity) {
                PeerIdentity.Encrypted -> Icons.Outlined.Lock
                PeerIdentity.Verified -> Icons.Outlined.VerifiedUser
                PeerIdentity.Unverified -> Icons.Outlined.GppMaybe
            },
            contentDescription = null,
            tint = when (identity) {
                PeerIdentity.Encrypted, PeerIdentity.Verified -> MaterialTheme.colorScheme.onSurfaceVariant
                PeerIdentity.Unverified -> MaterialTheme.colorScheme.error
            },
            modifier = Modifier.size(14.dp),
        )
        Spacer(Modifier.width(4.dp))
        Text(
            text = peerIdentityLabel(identity),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
