package com.bluechat.presentation.contacts

import com.bluechat.domain.model.Contact
import com.bluechat.domain.presence.Presence

data class ContactsUiState(
    val contacts: List<Contact> = emptyList(),
    val query: String = "",
    /** B5: presence per contact id. Absent means [Presence.NotNearby]. */
    val presence: Map<String, Presence> = emptyMap(),
    val isLoaded: Boolean = false,
    /** M3: this install's own key fingerprint, shown beside a contact's to compare them. */
    val ownFingerprint: String = "",
) {
    /**
     * Search matches the resolved name, the name the peer claimed, and the id.
     *
     * Including the announced name matters: after a local rename the peer's own name is no
     * longer shown anywhere, so searching for the only name you were ever told would otherwise
     * find nothing.
     */
    val visibleContacts: List<Contact>
        get() {
            val q = query.trim()
            if (q.isEmpty()) return contacts
            return contacts.filter { contact ->
                contact.displayName.contains(q, ignoreCase = true) ||
                    contact.announcedName?.contains(q, ignoreCase = true) == true ||
                    contact.contactId.contains(q, ignoreCase = true)
            }
        }

    fun presenceOf(contact: Contact): Presence = presence[contact.contactId] ?: Presence.NotNearby

    /**
     * M3 (design §5.4): the name an *older* contact already goes by, if [contact] shares it.
     * Someone you know showing up with a new key is a new contact, which is right, but it
     * should not pass for the one you know: "You already have a contact named Anna". Only the
     * newer of the two carries it. Renaming either one makes it go away.
     */
    fun olderNamesakeOf(contact: Contact): String? {
        if (!contact.isNamed) return null
        val name = contact.displayName.trim()
        return contacts.firstOrNull { other ->
            other.contactId != contact.contactId &&
                other.isNamed &&
                other.displayName.trim().equals(name, ignoreCase = true) &&
                (other.firstSeenAt < contact.firstSeenAt ||
                    (other.firstSeenAt == contact.firstSeenAt && other.contactId < contact.contactId))
        }?.displayName?.trim()
    }

    val isEmpty: Boolean get() = isLoaded && contacts.isEmpty()
    val hasNoMatches: Boolean get() = isLoaded && contacts.isNotEmpty() && visibleContacts.isEmpty()
}
