package com.bluechat.presentation.contacts

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.StarOutline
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.bluechat.domain.model.Contact
import com.bluechat.domain.presence.Presence
import com.bluechat.presentation.components.Avatar
import com.bluechat.presentation.components.PresenceIndicator
import com.bluechat.presentation.components.presenceLabel
import com.bluechat.ui.theme.BluechatTheme
import com.bluechat.util.formatRelativeTime

private data class ContactAction(val label: String, val icon: ImageVector, val run: () -> Unit)

/**
 * A contact: avatar, name (with presence and a star for favourites), then reachability and
 * the detail that tells two similar names apart.
 *
 * Tapping opens a menu (rename, favourite, block, delete); the trailing "⋮" says so. Screen
 * readers hear the tap as "Options for <name>" and get the four as custom actions too.
 */
@Composable
fun ContactRow(
    contact: Contact,
    presence: Presence,
    onRename: () -> Unit,
    onToggleFavourite: () -> Unit,
    onToggleBlocked: () -> Unit,
    onDelete: () -> Unit,
    onShowKey: () -> Unit,
    /** The name of an older contact this one shares its name with (M3); see `olderNamesakeOf`. */
    olderNamesake: String? = null,
) {
    var menuOpen by remember { mutableStateOf(false) }
    val actions = listOf(
        ContactAction("Rename", Icons.Outlined.Edit, onRename),
        ContactAction("Compare keys", Icons.Outlined.Key, onShowKey),
        ContactAction(
            if (contact.isFavourite) "Remove favourite" else "Add favourite",
            if (contact.isFavourite) Icons.Outlined.StarOutline else Icons.Filled.Star,
            onToggleFavourite,
        ),
        ContactAction(if (contact.isBlocked) "Unblock" else "Block", Icons.Outlined.Block, onToggleBlocked),
        ContactAction("Delete", Icons.Outlined.Delete, onDelete),
    )

    // B5: reachability first, because it decides what the user can do next.
    val reachability = presenceLabel(presence) ?: "Last seen ${formatRelativeTime(contact.lastSeenAt)}"
    val detail = when {
        // M3: first, because it is the one that matters for trust. A new key under a known name.
        olderNamesake != null -> "You already have a contact named “$olderNamesake”"
        // Showing the claimed name only when it differs makes a local rename visible, instead
        // of quietly hiding what the peer calls itself. "Only when it differs" is the point:
        // renaming a contact to exactly what it already announces used to produce
        // `Tablet / Calls itself “Tablet”` (device session 2026-12-26).
        contact.nickname != null && !contact.announcedName.isNullOrBlank() &&
            contact.nickname != contact.announcedName ->
            "Calls itself “${contact.announcedName}”"
        // M3, D4: an older build cannot prove who it is. Said in words, never colour alone.
        !contact.isVerified -> "Unverified"
        !contact.isNamed -> contact.fingerprint
        else -> null
    }

    Box {
        ListItem(
            leadingContent = { Avatar(name = contact.displayName) },
            headlineContent = {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    PresenceIndicator(presence)
                    Text(
                        text = contact.displayName,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (contact.isFavourite) {
                        Icon(
                            Icons.Filled.Star,
                            contentDescription = "Favourite",
                            tint = BluechatTheme.colors.favourite,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
            },
            supportingContent = {
                Text(
                    text = if (contact.isBlocked) "Blocked" else listOfNotNull(reachability, detail).joinToString(" · "),
                    color = if (contact.isBlocked) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    // Two, because [detail] comes after the reachability and is the half worth
                    // reading: on a 1080 px phone one line cut "You already have a contact
                    // named “Pixel2”" down to "You already have a contact na…", leaving a
                    // status and an unfinished warning (device session 2026-12-26). A row
                    // whose text fits on one line still takes one.
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            },
            trailingContent = { Icon(Icons.Outlined.MoreVert, contentDescription = null) },
            colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surface),
            modifier = Modifier
                // For the UI tests: on an iPad the chat list beside this one shows the same names.
                .testTag(CONTACT_ROW_TAG)
                .clickable(onClickLabel = "Options for ${contact.displayName}") { menuOpen = true }
                .semantics {
                    customActions = actions.map { CustomAccessibilityAction(it.label) { it.run(); true } }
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

/** The accessibility identifier of each contact row on iOS (Compose maps test tags to it). */
const val CONTACT_ROW_TAG = "contactRow"
