package com.bluechat.presentation.topic

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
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
import com.bluechat.presentation.components.BackButton
import com.bluechat.presentation.components.BannerTone
import com.bluechat.presentation.components.EmptyState
import com.bluechat.presentation.components.StatusBanner

/**
 * Starting a topic (M4 §4.3): a second, named chat with one person.
 *
 * No host and no relay, so nothing to explain about where messages go -- a topic travels the
 * same link as the direct chat. What does need saying is why you would want one, which the
 * name field's supporting text does.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NewTopicScreen(
    state: NewTopicUiState,
    onTitleChanged: (String) -> Unit,
    onSelect: (String) -> Unit,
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
                title = { Text("New topic") },
                navigationIcon = { BackButton(onBack) },
            )
        },
        floatingActionButton = {
            if (state.canCreate) {
                ExtendedFloatingActionButton(
                    onClick = onCreate,
                    // On iOS the text does not reach the accessibility label by itself.
                    modifier = Modifier.semantics { contentDescription = "Start topic" },
                    text = { Text("Start") },
                    icon = { Icon(Icons.Outlined.ChatBubbleOutline, contentDescription = null) },
                )
            }
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            state.error?.let { StatusBanner(message = it, tone = BannerTone.Error) }

            OutlinedTextField(
                value = state.title,
                onValueChange = onTitleChanged,
                label = { Text("Topic name") },
                supportingText = {
                    Text("A second chat with the same person, kept apart from the first. The name is how you tell them apart.")
                },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            )

            if (state.isLoaded && state.eligible.isEmpty()) {
                EmptyState(
                    icon = Icons.Outlined.ChatBubbleOutline,
                    title = "No one to start one with",
                    body = if (state.excluded > 0) {
                        "Your contacts are on a version that cannot keep two chats apart. They need to update first."
                    } else {
                        "Connect to someone first. You can start a topic with anyone you have chatted with."
                    },
                )
            } else {
                LazyColumn(Modifier.fillMaxSize()) {
                    items(state.eligible, key = Contact::contactId) { contact ->
                        PersonRow(
                            contact = contact,
                            isSelected = contact.contactId == state.selected,
                            onSelect = { onSelect(contact.contactId) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PersonRow(contact: Contact, isSelected: Boolean, onSelect: () -> Unit) {
    ListItem(
        headlineContent = { Text(contact.displayName) },
        leadingContent = { Avatar(name = contact.displayName) },
        // The row carries the choice, so the button itself takes no click of its own.
        trailingContent = { RadioButton(selected = isSelected, onClick = null) },
        modifier = Modifier
            .selectable(selected = isSelected, onClick = onSelect)
            .testTag("personRow"),
    )
}
