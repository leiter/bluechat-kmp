package com.bluechat.presentation.components

import androidx.compose.foundation.clickable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.bluechat.domain.model.Contact

/**
 * A favourite contact in the "new chat" picker, as opposed to [DeviceListItem] which shows a
 * radio contact.
 *
 * The difference is the point of B1: a contact persists whether or not it is currently
 * advertising, so this row has to be able to say "not in range" rather than simply vanish the
 * way a scan result does. Out of range, it is disabled (and announced so): tapping it would
 * start a connection that cannot succeed.
 */
@Composable
fun ContactListItem(
    contact: Contact,
    isInRange: Boolean,
    onClick: () -> Unit,
    onFavouriteClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    ListItem(
        headlineContent = { Text(contact.displayName) },
        supportingContent = {
            Text(
                text = when {
                    contact.isBlocked -> "Blocked"
                    isInRange -> "In range"
                    else -> "Not in range"
                },
                color = if (contact.isBlocked) MaterialTheme.colorScheme.error else muted,
            )
        },
        leadingContent = { Icon(Icons.Outlined.Person, contentDescription = null) },
        trailingContent = onFavouriteClick?.let { toggle ->
            { FavouriteButton(isFavourite = contact.isFavourite, onToggle = toggle, name = contact.displayName) }
        },
        colors = ListItemDefaults.colors(
            containerColor = MaterialTheme.colorScheme.surface,
            // Not faded with alpha, which would drop below readable contrast: the secondary
            // text colour is still 4.5:1.
            headlineColor = if (isInRange) MaterialTheme.colorScheme.onSurface else muted,
        ),
        modifier = modifier.clickable(
            enabled = isInRange,
            onClickLabel = "Chat with ${contact.displayName}",
            onClick = onClick,
        ),
    )
}
