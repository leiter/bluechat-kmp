package com.bluechat.presentation.device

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
import androidx.compose.material.icons.automirrored.outlined.BluetoothSearching
import androidx.compose.material.icons.outlined.CellTower
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.bluechat.presentation.components.BackButton
import com.bluechat.presentation.components.BannerTone
import com.bluechat.presentation.components.ContactListItem
import com.bluechat.presentation.components.DeviceListItem
import com.bluechat.presentation.components.EmptyState
import com.bluechat.presentation.components.SectionHeader
import com.bluechat.presentation.components.StatusBanner

/**
 * "New chat": favourites first (shown whether or not they are in range), then whatever the
 * scan finds nearby. [ScanControls] above the list; Server Mode is offered as the other way
 * to meet someone, by letting them find you.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DeviceScreen(
    state: DeviceUiState,
    onStartScan: () -> Unit,
    onStopScan: () -> Unit,
    onDeviceClicked: (String) -> Unit,
    onToggleFavourite: (contactId: String) -> Unit = {},
    onStartServer: () -> Unit = {},
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("New chat") },
                navigationIcon = { BackButton(onClick = onBack) },
            )
        },
        modifier = modifier,
    ) { padding ->
        Column(modifier = Modifier.fillMaxSize().padding(padding)) {
            ScanControls(
                isScanning = state.isScanning,
                onStartScan = onStartScan,
                onStopScan = onStopScan,
                onStartServer = onStartServer,
            )
            if (state.isScanning) {
                // Indeterminate: a scan has no end point. Hidden from screen readers; the
                // button already says "Stop Scan".
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
            if (state.isConnecting) ConnectingRow()
            state.errorMessage?.let { StatusBanner(message = it, tone = BannerTone.Error) }

            if (state.favouriteContacts.isEmpty() && state.scannedDevices.isEmpty()) {
                EmptyState(
                    icon = Icons.AutoMirrored.Outlined.BluetoothSearching,
                    title = if (state.isScanning) "Looking for people nearby…" else "Nobody found yet",
                    body = "The other phone has to be close by, with Bluechat in Server Mode.",
                )
            } else {
                DeviceList(state, onDeviceClicked, onToggleFavourite)
            }
        }
    }
}

@Composable
private fun ScanControls(
    isScanning: Boolean,
    onStartScan: () -> Unit,
    onStopScan: () -> Unit,
    onStartServer: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // One button that says what it will do, rather than Start and Stop side by side with
        // one of them always disabled.
        if (isScanning) {
            OutlinedButton(onClick = onStopScan) { Text("Stop Scan") }
        } else {
            Button(onClick = onStartScan) { Text("Start Scan") }
        }
        OutlinedButton(onClick = onStartServer) {
            Icon(Icons.Outlined.CellTower, contentDescription = null, modifier = Modifier.size(18.dp))
            Text("Server Mode", modifier = Modifier.padding(start = 8.dp))
        }
    }
}

@Composable
private fun ConnectingRow() {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(16.dp)
            .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
        Text("Connecting…", modifier = Modifier.padding(start = 12.dp))
    }
}

@Composable
private fun DeviceList(
    state: DeviceUiState,
    onDeviceClicked: (String) -> Unit,
    onToggleFavourite: (contactId: String) -> Unit,
) {
    val divider = @Composable { HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant) }
    // Rows are tagged for the UI tests: on a wide screen the chat list beside this one shows
    // the same names, so they look for a row with this identifier. (Tagging the list does
    // not help: iOS sees the rows as its siblings, not its children.)
    val rowTag = Modifier.testTag(PICKER_ROW_TAG)
    LazyColumn {
        if (state.favouriteContacts.isNotEmpty()) {
            item { SectionHeader("Favourites") }
            items(state.favouriteContacts, key = { "fav-" + it.contactId }) { contact ->
                // A favourite is shown whether or not it is advertising right now -- that is
                // the whole reason it is stored against an identity.
                ContactListItem(
                    contact = contact,
                    isInRange = state.knownByTransportId.containsKey(contact.lastTransportId),
                    onClick = { onDeviceClicked(contact.lastTransportId) },
                    onFavouriteClick = { onToggleFavourite(contact.contactId) },
                    modifier = rowTag,
                )
                divider()
            }
            item { SectionHeader("Nearby") }
        }

        items(state.scannedDevices, key = { it.identifier }) { device ->
            val contact = state.knownByTransportId[device.identifier]
            DeviceListItem(
                // A recognised device is shown under the name we know them by, not the name
                // their adapter happens to be advertising.
                device = contact?.let { device.copy(name = it.displayName) } ?: device,
                onClick = { onDeviceClicked(device.identifier) },
                isFavorite = contact?.isFavourite == true,
                // No star for a stranger. A favourite has to be stored against an identity
                // to mean anything, and we do not have one until they have announced
                // themselves -- so the affordance only appears once we do.
                onFavoriteClick = contact?.let { { onToggleFavourite(it.contactId) } },
                modifier = rowTag,
            )
            divider()
        }
    }
}

/** The accessibility identifier of each row in the picker on iOS (Compose maps test tags to it). */
const val PICKER_ROW_TAG = "pickerRow"
