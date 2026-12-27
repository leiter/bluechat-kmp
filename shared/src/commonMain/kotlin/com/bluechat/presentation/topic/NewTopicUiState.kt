package com.bluechat.presentation.topic

import com.bluechat.domain.model.Contact
import com.bluechat.domain.model.PeerProtocol

/**
 * Starting a topic (M4 §4.3): a second, named chat with somebody you already talk to.
 *
 * Unlike a group there is no host and no relay -- a topic is the same link as the direct chat,
 * carrying an id -- so this asks for two things only: who, and what it is called.
 */
data class NewTopicUiState(
    val title: String = "",
    val contacts: List<Contact> = emptyList(),
    /** The one contact picked, if any. A topic is with a person, not a crowd. */
    val selected: String? = null,
    val isLoaded: Boolean = false,
    val error: String? = null,
    /** Where to go once it exists: the new topic, opened on its person's link. */
    val created: Created? = null,
) {
    /** A new topic's id, and the address its chat screen opens on. */
    data class Created(val conversationId: String, val peerAddress: String?)

    /**
     * Only contacts whose build understands conversation ids (D9).
     *
     * To an older build a topic message is a message in the direct chat, so both sides would
     * read as a muddle and they could not answer into the topic at all. `createTopic` refuses
     * one anyway; leaving them out of the list is what stops the offer being made.
     */
    val eligible: List<Contact> get() = contacts.filter { it.supports(PeerProtocol.CONVERSATIONS) }

    /** How many known contacts are left out because their build is too old. */
    val excluded: Int get() = contacts.size - eligible.size

    /**
     * A name is required, where a group's is optional.
     *
     * A group without one is still obviously a group -- it has members, and the list calls it
     * "Group Chat". An unnamed topic is a second row with the same person's name on it, and
     * nothing on screen to say which is which.
     */
    val canCreate: Boolean get() = selected != null && title.isNotBlank()
}
