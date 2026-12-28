package com.bluechat.domain.repository

import com.bluechat.domain.model.ConversationInfo
import com.bluechat.domain.model.GroupCatchUp

/**
 * Topics and groups: which conversations exist beyond the direct chat with each person, who
 * is in them and what they are called (M2).
 *
 * Separate from [ConversationRepository], which holds what the *user* sets on a conversation
 * (pinned, muted, archived). This holds what the conversation *is*, partly learned from peers.
 * A direct chat has no entry: its id is the peer id and there is nothing else to know.
 */
interface ConversationDirectory {

    /**
     * What [conversationId] names, or `null` if this device has no record of it. A direct chat
     * has a record only once the user set a flag on it, and then comes back as
     * [com.bluechat.domain.model.ConversationKind.Direct] with no members.
     */
    suspend fun find(conversationId: String): ConversationInfo?

    /**
     * Starts a topic with [peerId], owned by us ([localPeerId]). Returns it with its new id, or
     * `null` when that peer's build cannot receive one.
     *
     * A build without `conversations` (M2) ignores the id and files the message in the direct
     * chat, so a topic with such a peer would read as a muddle of both on their side and could
     * not be answered into (D9). The UI must not offer a topic for a contact that does not
     * [com.bluechat.domain.model.Contact.supports]
     * [com.bluechat.domain.model.PeerProtocol.CONVERSATIONS]; this refuses it either way, so a
     * screen that forgets cannot create one.
     */
    suspend fun createTopic(peerId: String, localPeerId: String, title: String?): ConversationInfo?

    /**
     * M4 §4.3: records what a topic **[ownerId] owns** is called, creating it if this is the
     * first we have heard of it.
     *
     * [ownerId] is the link's peer, never a name off the envelope, and the rule the trust
     * rests on is that **only an owner names its own conversation**: an update for a topic we
     * own, or one owned by somebody else, changes nothing. So a peer can tell us about a
     * topic of theirs and can never rename ours, nor reach a conversation it is not in.
     *
     * @return true when something was written, which is what tells a caller the title was
     *   theirs to give.
     */
    suspend fun nameTopic(conversationId: String, ownerId: String, title: String?): Boolean

    /** M4 §4.3: the topics **we** own with [peerId] in them, to tell it what they are called. */
    suspend fun topicsWeOwnWith(peerId: String): List<ConversationInfo>

    /**
     * M4: makes a group this phone **hosts**, with [members] as its other members.
     *
     * Members whose build cannot receive a group are left out, the same rule as a topic's
     * (D9): to them a group message would be a message in a conversation they have never heard
     * of. Returns `null` if that leaves nobody -- a group of one has no one to relay to, and
     * the host's own relay would treat it as somebody else's.
     */
    suspend fun createGroup(title: String?, members: List<String>, localPeerId: String): ConversationInfo?

    /**
     * Records a topic a peer opened with us, learned from its first message. [peerId] created
     * it and is its only other member. Does nothing if [conversationId] is already known.
     */
    suspend fun rememberTopic(conversationId: String, peerId: String)

    /**
     * M4 §4.5: records a group [hostId] hosts and has told us we are in.
     *
     * [members] is everyone else bar the host, which is added to them: together they are
     * exactly who a group message may be accepted from. Updates the membership of a group we
     * already know, since a host may add people; the host of a known group is never changed,
     * so a second peer cannot take one over.
     */
    suspend fun rememberGroup(conversationId: String, hostId: String, title: String?, members: List<String>)

    /**
     * M4 §4.3: adds [members] to a group this phone **hosts**, and returns it with its new
     * membership, for the caller to announce. `null` if we do not host it, or if nobody named
     * can be added.
     *
     * Members whose build cannot receive a group are left out, the same rule and for the same
     * reason as [createGroup]'s (D9). Membership only grows: nobody is removed here, and
     * adding somebody already in is not an error -- a host may well re-send an invite.
     */
    /**
     * M6: takes [memberId] out of [conversationId], whoever hosts it.
     *
     * The caller has already decided this is allowed (`GroupDeparture`). Unlike `addToGroup`
     * there is no host guard here, because a *member* must apply a departure its host announced
     * to a group it does not own -- that is the normal case, not the exception.
     */
    suspend fun removeMember(conversationId: String, memberId: String)

    /**
     * M6: records that *we* have left [conversationId], keeping its history. False if it is not
     * a group or we had already left, so the timestamp stays the moment we went.
     */
    suspend fun markLeft(conversationId: String): Boolean

    /** M6: when we left [conversationId], or null while we are still in it. */
    suspend fun leftAt(conversationId: String): Long?

    suspend fun addToGroup(conversationId: String, members: List<String>): ConversationInfo?

    /** M4 §4.5: the groups this phone hosts, to tell their members about. */
    suspend fun groupsWeHost(): List<ConversationInfo>

    /**
     * M4 (D3): records that we now hold a group message written at [sentAt], so the next
     * catch-up asks only for what came after it. Only ever moves forward.
     *
     * A watermark, not a `MAX` over the messages: `chat_messages` keeps when a message reached
     * us, not when it was written, and a catch-up is in the author's clock.
     */
    suspend fun advanceCatchUp(conversationId: String, sentAt: Long)

    /** M4 (D3): the groups somebody else hosts, with how far each has caught up. */
    suspend fun groupsToCatchUpOn(): List<GroupCatchUp>
}
