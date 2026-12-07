package com.bluechat.presentation.server

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Groups
import androidx.compose.material.icons.outlined.PersonSearch
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.bluechat.domain.model.ConnectedClient
import com.bluechat.domain.model.ServerState
import com.bluechat.presentation.a11y.serverStateLabel
import com.bluechat.presentation.components.Avatar
import com.bluechat.presentation.components.BackButton
import com.bluechat.presentation.components.BannerTone
import com.bluechat.presentation.components.EmptyState
import com.bluechat.presentation.components.SectionHeader
import com.bluechat.presentation.components.StatusBanner
import com.bluechat.presentation.components.StatusLabel
import com.bluechat.ui.theme.BluechatTheme

/**
 * Server Mode: [ServerStatusCard] (running or not, Start/Stop), the group chat, and one row
 * per connected client.
 *
 * Leaving the screen does not stop the server: the session service keeps it running. Stopping
 * is an explicit act, here or from the notification.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ServerScreen(
    state: ServerUiState,
    onStartServer: () -> Unit,
    onStopServer: () -> Unit,
    onClientClicked: (String) -> Unit,
    onGroupChatClicked: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Server Mode") },
                navigationIcon = { BackButton(onClick = onBack) },
            )
        },
        modifier = modifier,
    ) { padding ->
        Column(modifier = Modifier.fillMaxSize().padding(padding)) {
            ServerStatusCard(
                serverState = state.serverState,
                isRunning = state.serverState.isWanted,
                onStart = onStartServer,
                onStop = onStopServer,
            )
            state.errorMessage?.let { StatusBanner(message = it, tone = BannerTone.Error) }

            // The group chat is open while the server runs, as before, even with nobody
            // connected: its history is there, and a message to nobody is marked Failed.
            if (state.isAdvertising) {
                GroupChatRow(clientCount = state.connectedClients.size, onClick = onGroupChatClicked)
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            }
            SectionHeader("Connected clients (${state.connectedClients.size})")
            if (state.connectedClients.isEmpty()) {
                EmptyState(
                    icon = Icons.Outlined.PersonSearch,
                    title = "No one connected",
                    body = if (state.isAdvertising) {
                        "Others can find you under \"New chat\" on their phone."
                    } else {
                        "Start the server so others can find you."
                    },
                )
            } else {
                LazyColumn {
                    items(state.connectedClients, key = { it.identifier }) { client ->
                        ClientRow(client = client, onClick = { onClientClicked(client.identifier) })
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    }
                }
            }
        }
    }
}

/** Running or not, in words and colour, with the one button that changes it. */
@Composable
private fun ServerStatusCard(
    serverState: ServerState,
    /** Running or waiting for Bluetooth: either way, Stop is what applies. */
    isRunning: Boolean,
    onStart: () -> Unit,
    onStop: () -> Unit,
) {
    val colors = BluechatTheme.colors
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        modifier = Modifier.fillMaxWidth().padding(16.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            StatusLabel(
                color = when (serverState) {
                    ServerState.Advertising -> colors.statusOnline
                    ServerState.WaitingForBluetooth -> colors.statusPending
                    ServerState.Error -> MaterialTheme.colorScheme.error
                    ServerState.Idle -> colors.statusOffline
                },
                text = serverStateLabel(serverState),
                // Announced when it changes, e.g. after Bluetooth was switched off.
                modifier = Modifier
                    .weight(1f, fill = false)
                    .semantics { liveRegion = LiveRegionMode.Polite },
            )
            // Both buttons exist under their own names (the UI tests use them), but only the
            // one that applies is shown.
            if (isRunning) {
                OutlinedButton(onClick = onStop) { Text("Stop Server") }
            } else {
                Button(onClick = onStart) { Text("Start Server") }
            }
        }
    }
}

@Composable
private fun GroupChatRow(clientCount: Int, onClick: () -> Unit) {
    ListItem(
        leadingContent = {
            Avatar(name = "Group", isGroup = true)
        },
        headlineContent = { Text("Group chat") },
        supportingContent = {
            Text(
                when (clientCount) {
                    0 -> "No one to send to yet"
                    1 -> "To 1 client"
                    else -> "To all $clientCount clients"
                }
            )
        },
        trailingContent = { Chevron() },
        colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surface),
        modifier = Modifier.clickable(onClickLabel = "Open group chat", onClick = onClick),
    )
}

/** A connected client. Its accessible name starts with the client's name (the UI tests rely on it). */
@Composable
private fun ClientRow(client: ConnectedClient, onClick: () -> Unit) {
    val name = client.name ?: "Unknown device"
    ListItem(
        leadingContent = { Avatar(name = name) },
        headlineContent = { Text(name) },
        supportingContent = { Text(client.identifier) },
        trailingContent = { Chevron() },
        colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surface),
        modifier = Modifier.clickable(onClickLabel = "Chat with $name", onClick = onClick),
    )
}

@Composable
private fun Chevron() {
    Icon(
        Icons.AutoMirrored.Filled.KeyboardArrowRight,
        contentDescription = null,
        modifier = Modifier.size(24.dp),
    )
}
