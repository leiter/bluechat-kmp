package com.bluechat.presentation.group

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Groups
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
 * Picking who is in a new group (M4 §4.5).
 *
 * The phone that makes a group hosts it, so the explanation on screen says so: every message
 * goes through this phone, and it keeps what members miss while they are away. That is a thing
 * worth knowing before you make one, not an implementation detail.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NewGroupScreen(
    state: NewGroupUiState,
    onTitleChanged: (String) -> Unit,
    onToggle: (String) -> Unit,
    onCreate: () -> Unit,
    onBack: () -> Unit,
) {
    Scaffold(
        // The FAB that finishes the job is at the bottom, and the keyboard sat on top of it:
        // a tap there went to the IME, so the screen looked broken unless you knew to put the
        // keyboard away first (found on a device).
        modifier = Modifier.imePadding(),
        topBar = {
            TopAppBar(
                title = { Text("New group") },
                navigationIcon = { BackButton(onBack) },
            )
        },
        floatingActionButton = {
            if (state.canCreate) {
                ExtendedFloatingActionButton(
                    onClick = onCreate,
                    // On iOS the text does not reach the accessibility label by itself.
                    modifier = Modifier.semantics { contentDescription = "Create group" },
                    text = { Text("Create") },
                    icon = { androidx.compose.material3.Icon(Icons.Outlined.Groups, contentDescription = null) },
                )
            }
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            state.error?.let { StatusBanner(message = it, tone = BannerTone.Error) }

            OutlinedTextField(
                value = state.title,
                onValueChange = onTitleChanged,
                label = { Text("Group name") },
                supportingText = { Text("Optional. This phone hosts the group: messages pass through it, and it holds what members miss.") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            )

            if (state.isLoaded && state.eligible.isEmpty()) {
                EmptyState(
                    icon = Icons.Outlined.Groups,
                    title = "No one to add yet",
                    body = if (state.excluded > 0) {
                        "Your contacts are on a version that cannot join a group. They need to update first."
                    } else {
                        "Connect to someone first. People you have chatted with can be added to a group."
                    },
                )
            } else {
                LazyColumn(Modifier.fillMaxSize()) {
                    items(state.eligible, key = Contact::contactId) { contact ->
                        MemberRow(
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
private fun MemberRow(contact: Contact, isSelected: Boolean, onToggle: () -> Unit) {
    ListItem(
        headlineContent = { Text(contact.displayName) },
        leadingContent = { Avatar(name = contact.displayName) },
        // The row carries the toggle, so the box itself takes no click of its own.
        trailingContent = { Checkbox(checked = isSelected, onCheckedChange = null) },
        modifier = Modifier
            .toggleable(value = isSelected, onValueChange = { onToggle() })
            .testTag("memberRow"),
    )
}
