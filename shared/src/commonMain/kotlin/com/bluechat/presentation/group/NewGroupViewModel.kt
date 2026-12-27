package com.bluechat.presentation.group

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.bluechat.domain.conversation.GroupInvites
import com.bluechat.domain.identity.LocalIdentity
import com.bluechat.domain.repository.ContactRepository
import com.bluechat.domain.repository.ConversationDirectory
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

class NewGroupViewModel(
    contactRepository: ContactRepository,
    private val conversations: ConversationDirectory,
    private val identity: LocalIdentity,
    private val invites: GroupInvites,
) : ViewModel() {

    private val _state = MutableStateFlow(NewGroupUiState())

    val state = combine(_state, contactRepository.observeAll()) { state, contacts ->
        state.copy(contacts = contacts, isLoaded = true)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), NewGroupUiState())

    fun onTitleChanged(title: String) = _state.update { it.copy(title = title, error = null) }

    fun onToggle(contactId: String) = _state.update {
        val selected = if (contactId in it.selected) it.selected - contactId else it.selected + contactId
        it.copy(selected = selected, error = null)
    }

    fun create() {
        // `_state`, not the combined `state`: that one is `WhileSubscribed`, so with nothing
        // collecting it still reads its initial value and every pick would be lost.
        val now = _state.value
        if (!now.canCreate) return
        viewModelScope.launch {
            val group = conversations.createGroup(
                title = now.title,
                members = now.selected.toList(),
                localPeerId = identity.peerId,
            )
            // Tell whoever is already connected straight away. The rest are told when they
            // next connect; without this, a group made with somebody standing right there
            // would not reach them until they had disconnected and come back.
            group?.let { runCatching { invites.announce(it.conversationId) } }
            _state.update {
                if (group == null) {
                    // createGroup drops members whose build cannot receive a group, so the
                    // only way to get nothing back is for every one of them to have downgraded
                    // since the list was drawn.
                    it.copy(error = "Nobody left who can be in a group. They may be on an older version.")
                } else {
                    it.copy(created = group.conversationId)
                }
            }
        }
    }
}
