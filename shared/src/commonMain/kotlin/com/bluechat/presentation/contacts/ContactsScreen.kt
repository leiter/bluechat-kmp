package com.bluechat.presentation.contacts

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.People
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.SearchOff
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.bluechat.domain.model.Contact
import com.bluechat.presentation.components.BackButton
import com.bluechat.presentation.components.EmptyState

/**
 * Everyone the app has met: a search field and [ContactRow]s, each with a menu to rename,
 * compare keys, favourite, block or delete. Dialogs: [RenameDialog], [CompareKeysDialog],
 * [DeleteContactDialog].
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ContactsScreen(
    state: ContactsUiState,
    onQueryChanged: (String) -> Unit,
    onRename: (contactId: String, nickname: String) -> Unit,
    onSetBlocked: (contactId: String, blocked: Boolean) -> Unit,
    onSetFavourite: (contactId: String, favourite: Boolean) -> Unit,
    onDelete: (contactId: String) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var renaming by remember { mutableStateOf<Contact?>(null) }
    var deleting by remember { mutableStateOf<Contact?>(null) }
    var comparingKeys by remember { mutableStateOf<Contact?>(null) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Contacts") },
                navigationIcon = { BackButton(onClick = onBack) },
            )
        },
        modifier = modifier,
    ) { padding ->
        Column(modifier = Modifier.fillMaxSize().padding(padding)) {
            OutlinedTextField(
                value = state.query,
                onValueChange = onQueryChanged,
                label = { Text("Search contacts") },
                leadingIcon = { Icon(Icons.Outlined.Search, contentDescription = null) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            )

            when {
                state.isEmpty -> EmptyState(
                    icon = Icons.Outlined.People,
                    title = "No contacts yet",
                    body = "Anyone you connect to is added here automatically.",
                )

                state.hasNoMatches -> EmptyState(
                    icon = Icons.Outlined.SearchOff,
                    title = "No matches",
                    body = "Nothing here matches \"${state.query}\".",
                )

                else -> LazyColumn(modifier = Modifier.weight(1f)) {
                    items(state.visibleContacts, key = { it.contactId }) { contact ->
                        ContactRow(
                            contact = contact,
                            presence = state.presenceOf(contact),
                            onRename = { renaming = contact },
                            onToggleFavourite = { onSetFavourite(contact.contactId, !contact.isFavourite) },
                            onToggleBlocked = { onSetBlocked(contact.contactId, !contact.isBlocked) },
                            onDelete = { deleting = contact },
                            onShowKey = { comparingKeys = contact },
                            olderNamesake = state.olderNamesakeOf(contact),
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

    renaming?.let { contact ->
        RenameDialog(
            contact = contact,
            onDismiss = { renaming = null },
            onConfirm = { nickname ->
                onRename(contact.contactId, nickname)
                renaming = null
            },
        )
    }

    comparingKeys?.let { contact ->
        CompareKeysDialog(contact = contact, ownFingerprint = state.ownFingerprint, onDismiss = { comparingKeys = null })
    }

    deleting?.let { contact ->
        DeleteContactDialog(
            contact = contact,
            onConfirm = {
                onDelete(contact.contactId)
                deleting = null
            },
            onDismiss = { deleting = null },
        )
    }
}
