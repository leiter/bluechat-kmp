package com.bluechat.presentation.topic

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.bluechat.domain.conversation.TopicNames
import com.bluechat.domain.identity.LocalIdentity
import com.bluechat.domain.repository.ContactRepository
import com.bluechat.domain.repository.ConversationDirectory
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

class NewTopicViewModel(
    private val contactRepository: ContactRepository,
    private val conversations: ConversationDirectory,
    private val identity: LocalIdentity,
    private val names: TopicNames,
) : ViewModel() {

    private val _state = MutableStateFlow(NewTopicUiState())

    val state = combine(_state, contactRepository.observeAll()) { state, contacts ->
        state.copy(contacts = contacts, isLoaded = true)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), NewTopicUiState())

    fun onTitleChanged(title: String) = _state.update { it.copy(title = title, error = null) }

    /** Picking the same person again clears the choice, so a tap is always undoable. */
    fun onSelect(contactId: String) = _state.update {
        it.copy(selected = if (it.selected == contactId) null else contactId, error = null)
    }

    fun create() {
        // `_state`, not the combined `state`: that one is `WhileSubscribed`, so with nothing
        // collecting it still reads its initial value and the choice would be lost.
        val now = _state.value
        val peerId = now.selected ?: return
        if (!now.canCreate) return
        viewModelScope.launch {
            // From the repository, not from `_state`: the contacts live only in the
            // combined `state`, so reading them here gave null every time -- the same
            // `_state`/`state` split as the group screen, failing the other way round.
            // A topic rides the direct chat's link, so it opens on the same address; null
            // if we have never connected, and then the chat offers Connect as usual.
            val address = contactRepository.observeAll().first()
                .firstOrNull { it.contactId == peerId }?.lastTransportId
            val topic = conversations.createTopic(
                peerId = peerId,
                localPeerId = identity.peerId,
                title = now.title.trim(),
            )
            // Tell them straight away if they are connected; otherwise the next connection
            // does it. Without this, a topic started with somebody standing right there stays
            // nameless to them until they have been away and come back -- which is what
            // defect #37 was for groups.
            topic?.let { names.announce(peerId, it.conversationId, it.title) }
            _state.update {
                if (topic == null) {
                    // The list only offers contacts that announced `conversations`, so this
                    // means they downgraded since it was drawn.
                    it.copy(error = "They cannot have a second chat. They may be on an older version.")
                } else {
                    it.copy(
                        created = NewTopicUiState.Created(
                            conversationId = topic.conversationId,
                            peerAddress = address,
                        ),
                    )
                }
            }
        }
    }
}
