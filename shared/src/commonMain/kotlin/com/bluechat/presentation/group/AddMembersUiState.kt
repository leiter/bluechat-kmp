package com.bluechat.presentation.group

import com.bluechat.domain.model.Contact
import com.bluechat.domain.model.PeerProtocol

/**
 * Adding people to a group that already exists (M4 §4.3).
 *
 * Only the host of a group may change it, so this screen exists only for a group we host. The
 * membership it edits only ever grows: removing somebody is leaving, which is M6, and dropping
 * a member here would silently cost them everything they had already said.
 */
data class AddMembersUiState(
    /** The group's own name, for the heading; null while it is still being looked up. */
    val groupTitle: String? = null,
    val contacts: List<Contact> = emptyList(),
    /** Who is in the group already, so they are not offered a second time. */
    val alreadyIn: Set<String> = emptySet(),
    /** Contact ids ticked so far. */
    val selected: Set<String> = emptySet(),
    /** True once the group has been looked up, so an empty list means empty and not pending. */
    val isLoaded: Boolean = false,
    /** Why nobody could be added, if nobody could. */
    val error: String? = null,
    /** How many were added, once they have been, for the caller to close the screen. */
    val added: Int? = null,
) {
    /**
     * Who can still be added: a build that can be in a group at all (D9), and not somebody who
     * is in this one already. Ticking a member a second time would promise a change that
     * `addToGroup` would quietly make nothing of.
     */
    val eligible: List<Contact> get() = contacts
        .filter { it.supports(PeerProtocol.GROUPS) && it.contactId !in alreadyIn }

    /** How many known contacts are left out because their build is too old. */
    val excluded: Int get() = contacts.count { !it.supports(PeerProtocol.GROUPS) }

    val canAdd: Boolean get() = selected.isNotEmpty()
}
