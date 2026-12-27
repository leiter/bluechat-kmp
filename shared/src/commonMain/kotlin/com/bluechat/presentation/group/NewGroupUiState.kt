package com.bluechat.presentation.group

import com.bluechat.domain.model.Contact
import com.bluechat.domain.model.PeerProtocol

/**
 * Making a group (M4 §4.5). The phone that makes one **hosts** it, which is not a cosmetic
 * role: every message passes through the host, and it holds what absent members missed.
 */
data class NewGroupUiState(
    val title: String = "",
    val contacts: List<Contact> = emptyList(),
    /** Contact ids ticked so far. We are never in it: a host is not its own member. */
    val selected: Set<String> = emptySet(),
    val isLoaded: Boolean = false,
    /** Why the group could not be made, if it could not. */
    val error: String? = null,
    /** The new group's id once it exists, for the caller to open it. */
    val created: String? = null,
) {
    /**
     * Only contacts whose build can be in a group (D9).
     *
     * Shown rather than silently dropped at creation would be kinder still, but a contact that
     * cannot receive a group message has no place in the list you pick from: ticking it would
     * promise something the group cannot keep.
     */
    val eligible: List<Contact> get() = contacts.filter { it.supports(PeerProtocol.GROUPS) }

    /** How many known contacts are left out because their build is too old. */
    val excluded: Int get() = contacts.size - eligible.size

    val canCreate: Boolean get() = selected.isNotEmpty()
}
