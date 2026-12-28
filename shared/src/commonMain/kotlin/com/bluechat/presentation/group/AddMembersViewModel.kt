package com.bluechat.presentation.group

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.bluechat.domain.conversation.GroupInvites
import com.bluechat.domain.repository.ContactRepository
import com.bluechat.domain.repository.ConversationDirectory
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Adding people to a group this phone hosts (M4 §4.3).
 *
 * Everyone is told, not only the newcomer. A member who never hears of the new membership will
 * refuse the newcomer's relayed messages, because a group message is accepted from a member and
 * from nobody else -- so a half-announced group looks to that member like somebody shouting
 * from outside.
 */
class AddMembersViewModel(
    private val conversationId: String,
    contactRepository: ContactRepository,
    private val conversations: ConversationDirectory,
    private val invites: GroupInvites,
) : ViewModel() {

    private val _state = MutableStateFlow(AddMembersUiState())

    val state = combine(_state, contactRepository.observeAll()) { state, contacts ->
        state.copy(contacts = contacts)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), AddMembersUiState())

    init {
        viewModelScope.launch {
            val group = conversations.groupsWeHost().firstOrNull { it.conversationId == conversationId }
            _state.update {
                it.copy(
                    groupTitle = group?.title,
                    alreadyIn = group?.members.orEmpty().toSet(),
                    isLoaded = true,
                    // A group we do not host has no screen here. Reached only if the group was
                    // deleted between the chat opening and this screen being asked for.
                    error = if (group == null) "This group is gone." else null,
                )
            }
        }
    }

    fun onToggle(contactId: String) = _state.update {
        val selected = if (contactId in it.selected) it.selected - contactId else it.selected + contactId
        it.copy(selected = selected, error = null)
    }

    fun add() {
        // `_state`, not the combined `state`: that one is `WhileSubscribed`, so with nothing
        // collecting it still reads its initial value and every pick would be lost.
        val now = _state.value
        if (!now.canAdd) return
        viewModelScope.launch {
            val group = conversations.addToGroup(conversationId, now.selected.toList())
            // Everyone, including whoever was already in: see the note on this class.
            group?.let { runCatching { invites.announce(it.conversationId) } }
            _state.update {
                if (group == null) {
                    it.copy(error = "Nobody could be added. They may be on an older version.")
                } else {
                    it.copy(
                        added = now.selected.size,
                        alreadyIn = group.members.toSet(),
                        selected = emptySet(),
                    )
                }
            }
        }
    }
}
