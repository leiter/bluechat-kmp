package com.bluechat.presentation.conversations

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.outlined.Archive
import androidx.compose.material.icons.outlined.CellTower
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.Forum
import androidx.compose.material.icons.outlined.Groups
import androidx.compose.material.icons.outlined.People
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import com.bluechat.domain.model.Conversation
import com.bluechat.presentation.components.BackButton
import com.bluechat.presentation.components.BannerTone
import com.bluechat.presentation.components.EmptyState
import com.bluechat.presentation.components.StatusBanner

/**
 * The home screen: conversations, not a radio scanner.
 *
 * Finding a device is now a deliberate act ("New chat") rather than the first thing the app
 * makes you do. Everything the app has ever talked to is here whether or not it is in range,
 * because a conversation is history, not a live connection.
 *
 * On a wide screen this is the left pane, and [selectedConversationId] is the chat open on
 * the right.
 */
@Composable
fun ConversationsScreen(
    state: ConversationsUiState,
    onConversationClicked: (Conversation) -> Unit,
    onNewChat: () -> Unit,
    onTogglePinned: (String, Boolean) -> Unit,
    onToggleMuted: (String, Boolean) -> Unit,
    onSetArchived: (String, Boolean) -> Unit,
    onDelete: (String) -> Unit,
    onToggleShowArchived: () -> Unit,
    onContacts: () -> Unit,
    onServerMode: () -> Unit,
    onSettingsClicked: () -> Unit,
    onNewGroup: () -> Unit = {},
    onNewTopic: () -> Unit = {},
    onDismissError: () -> Unit = {},
    selectedConversationId: String? = null,
    modifier: Modifier = Modifier,
) {
    var deleting by remember { mutableStateOf<Conversation?>(null) }

    Scaffold(
        topBar = {
            ConversationsTopBar(
                showArchived = state.showArchived,
                archivedCount = state.archivedCount,
                onToggleShowArchived = onToggleShowArchived,
                onContacts = onContacts,
                onServerMode = onServerMode,
                onSettings = onSettingsClicked,
                onNewGroup = onNewGroup,
                onNewTopic = onNewTopic,
            )
        },
        floatingActionButton = {
            if (!state.showArchived) {
                ExtendedFloatingActionButton(
                    onClick = onNewChat,
                    text = { Text("New chat") },
                    icon = { Icon(Icons.Filled.Add, contentDescription = null) },
                    // Named explicitly: on iOS the extended FAB's text does not reach the
                    // accessibility label, and VoiceOver (and the UI tests) found an unnamed
                    // button. Android reads this description in place of the text.
                    modifier = Modifier.semantics { contentDescription = "New chat" },
                )
            }
        },
        modifier = modifier,
    ) { padding ->
        Column(modifier = Modifier.fillMaxSize().padding(padding)) {
            state.errorMessage?.let {
                StatusBanner(message = it, tone = BannerTone.Error, onDismiss = onDismissError)
            }
            when {
                state.isEmpty && state.showArchived -> EmptyState(
                    icon = Icons.Outlined.Archive,
                    title = "Nothing archived",
                    body = "Archived chats will appear here.",
                )
                state.isEmpty -> EmptyState(
                    icon = Icons.Outlined.Forum,
                    title = "No chats yet",
                    body = "Find someone nearby to start a conversation.",
                    action = { TextButton(onClick = onNewChat) { Text("Find someone nearby") } },
                )
                // Leaves room under the last row for the floating button.
                else -> LazyColumn(contentPadding = PaddingValues(bottom = 88.dp)) {
                    items(state.visibleConversations, key = { it.conversationId }) { conversation ->
                        ConversationRow(
                            conversation = conversation,
                            presence = state.presenceOf(conversation),
                            selected = conversation.conversationId == selectedConversationId,
                            onClick = { onConversationClicked(conversation) },
                            onTogglePinned = { onTogglePinned(conversation.conversationId, !conversation.isPinned) },
                            onToggleMuted = { onToggleMuted(conversation.conversationId, !conversation.isMuted) },
                            onToggleArchived = { onSetArchived(conversation.conversationId, !conversation.isArchived) },
                            onDelete = { deleting = conversation },
                        )
                        HorizontalDivider(
                            color = MaterialTheme.colorScheme.outlineVariant,
                            modifier = Modifier.padding(start = 72.dp),
                        )
                    }
                }
            }
        }
    }

    deleting?.let { conversation ->
        DeleteConversationDialog(
            conversation = conversation,
            onConfirm = {
                onDelete(conversation.conversationId)
                deleting = null
            },
            onDismiss = { deleting = null },
        )
    }
}

/**
 * "Chats" with the archive switch and the three ways out of the list. Icon buttons carry the
 * names screen readers and the UI tests use: "Contacts", "Server Mode", "Settings".
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ConversationsTopBar(
    showArchived: Boolean,
    archivedCount: Int,
    onToggleShowArchived: () -> Unit,
    onContacts: () -> Unit,
    onServerMode: () -> Unit,
    onSettings: () -> Unit,
    onNewGroup: () -> Unit,
    onNewTopic: () -> Unit,
) {
    TopAppBar(
        title = { Text(if (showArchived) "Archived" else "Chats") },
        navigationIcon = {
            if (showArchived) BackButton(onClick = onToggleShowArchived)
        },
        actions = {
            if (!showArchived && archivedCount > 0) {
                TextButton(onClick = onToggleShowArchived) { Text("Archived ($archivedCount)") }
            }
            TopBarIcon(Icons.Outlined.ChatBubbleOutline, "New topic", onNewTopic)
            TopBarIcon(Icons.Outlined.Groups, "New group", onNewGroup)
            TopBarIcon(Icons.Outlined.People, "Contacts", onContacts)
            TopBarIcon(Icons.Outlined.CellTower, "Server Mode", onServerMode)
            TopBarIcon(Icons.Outlined.Settings, "Settings", onSettings)
        },
    )
}

@Composable
private fun TopBarIcon(icon: ImageVector, label: String, onClick: () -> Unit) {
    IconButton(onClick = onClick) { Icon(icon, contentDescription = label) }
}

@Composable
private fun DeleteConversationDialog(
    conversation: Conversation,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Delete chat with ${conversation.title}?") },
        text = {
            Text(
                // Say exactly what goes and what stays. "Delete chat" is ambiguous about
                // the contact, and the messages are unrecoverable -- there is no copy on a
                // server to restore from.
                //
                // The reassurance is conditional on there actually being a contact. A
                // conversation can outlive its contact (deleting a contact keeps the
                // history), and promising that a contact "stays" when none exists is just
                // a lie -- it is exactly the case where the title is a raw id.
                when {
                    conversation.isGroup ->
                        "All messages in this chat are deleted permanently."
                    conversation.isKnownContact ->
                        "All messages are deleted permanently. ${conversation.title} stays in your contacts."
                    else ->
                        "All messages are deleted permanently. This peer is not in your contacts."
                }
            )
        },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text("Delete", color = MaterialTheme.colorScheme.error)
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** The detail pane on a wide screen before anything is chosen in the list beside it. */
@Composable
fun NoChatOpen(modifier: Modifier = Modifier) {
    EmptyState(
        icon = Icons.Outlined.Forum,
        title = "No chat open",
        body = "Choose a chat from the list, or start a new one.",
        modifier = modifier,
    )
}
