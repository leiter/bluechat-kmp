package com.bluechat.presentation.components

import androidx.compose.foundation.clickable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Bluetooth
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.bluechat.domain.model.BleDevice

/**
 * A device found by the scan. Tapping it connects; a star appears only once we know who it is
 * (see the device screen).
 */
@Composable
fun DeviceListItem(
    device: BleDevice,
    onClick: () -> Unit,
    isFavorite: Boolean = false,
    onFavoriteClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val name = device.name ?: "Unknown device"
    ListItem(
        headlineContent = { Text(name) },
        supportingContent = {
            // The address only helps tell two unnamed devices apart; the signal is what helps
            // choose between them.
            Text(device.rssi?.let { "${device.identifier} · $it dBm" } ?: device.identifier)
        },
        leadingContent = {
            Icon(Icons.Outlined.Bluetooth, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
        },
        trailingContent = onFavoriteClick?.let { toggle ->
            { FavouriteButton(isFavourite = isFavorite, onToggle = toggle, name = name) }
        },
        colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surface),
        modifier = modifier.clickable(onClickLabel = "Chat with $name", onClick = onClick),
    )
}
