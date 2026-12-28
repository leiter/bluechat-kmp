package com.bluechat.presentation.group

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Groups
import androidx.compose.material.icons.outlined.PersonAdd
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.bluechat.domain.model.Contact
import com.bluechat.presentation.components.Avatar
import com.bluechat.presentation.components.BannerTone
import com.bluechat.presentation.components.BackButton
import com.bluechat.presentation.components.EmptyState
import com.bluechat.presentation.components.StatusBanner

/**
 * Adding people to a group this phone hosts (M4 §4.3).
 *
 * Who is in already is not offered again, and the line under the heading says how many that is
 * -- a picker that silently omits people looks broken unless it says why.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddMembersScreen(
    state: AddMembersUiState,
    onToggle: (String) -> Unit,
    onAdd: () -> Unit,
    onBack: () -> Unit,
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(state.groupTitle?.takeIf { it.isNotBlank() } ?: "Add people") },
                navigationIcon = { BackButton(onBack) },
            )
        },
        floatingActionButton = {
            if (state.canAdd) {
                ExtendedFloatingActionButton(
                    onClick = onAdd,
                    // On iOS the text does not reach the accessibility label by itself.
                    modifier = Modifier.semantics { contentDescription = "Add to group" },
                    text = { Text("Add") },
                    icon = { Icon(Icons.Outlined.PersonAdd, contentDescription = null) },
                )
            }
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            state.error?.let { StatusBanner(message = it, tone = BannerTone.Error) }

            if (state.alreadyIn.isNotEmpty()) {
                Text(
                    text = "${state.alreadyIn.size} already in this group.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                )
            }

            if (state.isLoaded && state.eligible.isEmpty()) {
                EmptyState(
                    icon = Icons.Outlined.Groups,
                    title = "Nobody left to add",
                    body = when {
                        state.excluded > 0 ->
                            "Everyone else you know is on a version that cannot join a group. They need to update first."
                        state.alreadyIn.isNotEmpty() ->
                            "Everyone you have chatted with is in this group already."
                        else ->
                            "Connect to someone first. People you have chatted with can be added to this group."
                    },
                )
            } else {
                LazyColumn(Modifier.fillMaxSize()) {
                    items(state.eligible, key = Contact::contactId) { contact ->
                        AddMemberRow(
                            contact = contact,
                            isSelected = contact.contactId in state.selected,
                            onToggle = { onToggle(contact.contactId) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun AddMemberRow(contact: Contact, isSelected: Boolean, onToggle: () -> Unit) {
    ListItem(
        headlineContent = { Text(contact.displayName) },
        leadingContent = { Avatar(name = contact.displayName) },
        // The row carries the toggle, so the box itself takes no click of its own.
        trailingContent = { Checkbox(checked = isSelected, onCheckedChange = null) },
        modifier = Modifier
            .toggleable(value = isSelected, onValueChange = { onToggle() })
            .testTag("addMemberRow"),
    )
}
