package com.bluechat.presentation.conversations

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.outlined.Archive
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.NotificationsOff
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material.icons.outlined.Unarchive
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.bluechat.domain.model.Conversation
import com.bluechat.domain.presence.Presence
import com.bluechat.presentation.components.Avatar
import com.bluechat.presentation.components.PresenceIndicator
import com.bluechat.presentation.components.UnreadBadge
import com.bluechat.util.formatRelativeTime

/** One action from a row's long-press menu. Also offered to screen readers as a custom action. */
private data class RowAction(val label: String, val icon: ImageVector, val run: () -> Unit)

/**
 * One chat in the list: avatar, name with its state (presence, pinned, muted), the last
 * message, and time plus unread count on the right.
 *
 * Tap opens it. Long-press opens pin/mute/archive/delete; screen-reader users get the same
 * four as custom actions on the row (TalkBack's actions menu, VoiceOver's rotor), because a
 * long press is hard to discover without seeing the screen.
 *
 * [selected] marks the chat open in the other pane on a wide screen.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ConversationRow(
    conversation: Conversation,
    presence: Presence,
    selected: Boolean,
    onClick: () -> Unit,
    onTogglePinned: () -> Unit,
    onToggleMuted: () -> Unit,
    onToggleArchived: () -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var menuOpen by remember { mutableStateOf(false) }
    val actions = listOf(
        RowAction(
            if (conversation.isPinned) "Unpin" else "Pin",
            if (conversation.isPinned) Icons.Outlined.PushPin else Icons.Filled.PushPin,
            onTogglePinned,
        ),
        RowAction(
            if (conversation.isMuted) "Unmute" else "Mute",
            if (conversation.isMuted) Icons.Outlined.Notifications else Icons.Outlined.NotificationsOff,
            onToggleMuted,
        ),
        RowAction(
            if (conversation.isArchived) "Unarchive" else "Archive",
            if (conversation.isArchived) Icons.Outlined.Unarchive else Icons.Outlined.Archive,
            onToggleArchived,
        ),
        RowAction("Delete", Icons.Outlined.Delete, onDelete),
    )
    val secondary = MaterialTheme.colorScheme.onSurfaceVariant

    Box(modifier) {
        ListItem(
            leadingContent = { Avatar(name = conversation.title, isGroup = conversation.isGroup) },
            headlineContent = {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    PresenceIndicator(presence)
                    Text(
                        text = conversation.title,
                        fontWeight = if (conversation.hasUnread) FontWeight.Bold else FontWeight.Normal,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (conversation.isPinned) StateIcon(Icons.Filled.PushPin, "Pinned")
                    if (conversation.isMuted) StateIcon(Icons.Outlined.NotificationsOff, "Muted")
                }
            },
            supportingContent = {
                Text(
                    // "You: " marks our own last message, so the list does not read as though
                    // the other person said it.
                    text = conversation.preview
                        ?.let { if (conversation.previewIsFromLocalUser) "You: $it" else it }
                        ?: "No messages yet",
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            },
            trailingContent = {
                Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = formatRelativeTime(conversation.lastMessageAt),
                        style = MaterialTheme.typography.labelSmall,
                        color = if (conversation.hasUnread && !conversation.isMuted) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            secondary
                        },
                    )
                    if (conversation.hasUnread) {
                        UnreadBadge(conversation.unreadCount, muted = conversation.isMuted)
                    }
                }
            },
            colors = ListItemDefaults.colors(
                containerColor = if (selected) {
                    MaterialTheme.colorScheme.secondaryContainer
                } else {
                    MaterialTheme.colorScheme.surface
                },
            ),
            modifier = Modifier
                .combinedClickable(
                    onClickLabel = "Open chat",
                    onLongClickLabel = "More options",
                    onClick = onClick,
                    onLongClick = { menuOpen = true },
                )
                .semantics {
                    this.selected = selected
                    customActions = actions.map { action ->
                        CustomAccessibilityAction(action.label) { action.run(); true }
                    }
                },
        )

        DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
            actions.forEach { action ->
                DropdownMenuItem(
                    text = { Text(action.label) },
                    leadingIcon = { Icon(action.icon, contentDescription = null) },
                    onClick = {
                        menuOpen = false
                        action.run()
                    },
                )
            }
        }
    }
}

/** A small state icon after the name; its description is part of what the row reads out. */
@Composable
private fun StateIcon(icon: ImageVector, description: String) {
    Icon(
        imageVector = icon,
        contentDescription = description,
        tint = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.size(16.dp),
    )
}
