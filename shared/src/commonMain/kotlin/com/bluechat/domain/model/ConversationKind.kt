package com.bluechat.domain.model

/**
 * What kind of conversation an id names (M2, `doc/design-identity-conversations.md` §4).
 *
 * - [Direct]: *the* chat with one person. Its id is that person's peer id, locally, and it
 *   travels as *no* conversation id on the wire, which is what every build before M2 sends.
 * - [Topic]: another chat with the same person, with a title (D1). Its id is a UUID chosen by
 *   whoever created it, and it travels with every message.
 * - [Group]: several people through a host phone in Server Mode. Today only the host's
 *   `broadcast` thread; real groups with their own ids come in M4.
 */
enum class ConversationKind { Direct, Topic, Group }

/** What this device knows about a topic or group: who is in it and what it is called. */
data class ConversationInfo(
    val conversationId: String,
    val kind: ConversationKind,
    val title: String?,
    /** Who may change it: the creator of a topic, the host of a group (§4.3). */
    val ownerId: String?,
    /** The *other* members' peer ids. We are never listed. */
    val members: List<String>,
)

/**
 * One group a member has to ask its host about when a link to that host comes up (M4 §4.4
 * step 3, D3), and how far it has already caught up.
 *
 * Only groups somebody else hosts: a group of our own is where the backlog is kept, so there is
 * nothing to ask.
 */
data class GroupCatchUp(
    val conversationId: String,
    /** The host, which is who to ask. */
    val hostId: String,
    /** The author's clock on the newest message we hold, or 0 for none. */
    val since: Long,
)
