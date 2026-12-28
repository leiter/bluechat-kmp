package com.bluechat.domain.group

import com.bluechat.domain.model.ConversationInfo
import com.bluechat.domain.model.ConversationKind

/**
 * Who may tell us that somebody has left a group (M6).
 *
 * **Membership changes come from the host, always.** A leaver tells its host and the host tells
 * everyone else, exactly as a group's read counts are tallied by the host rather than relayed
 * (M4 §4.4). That is not a new concession: the host already decides what reaches whom, so a host
 * that wanted somebody gone could simply stop relaying them. Letting it say so out loud costs
 * nothing it did not already have, and it is the only arrangement under which the members agree
 * about who is in the group -- the alternative, each member believing whoever reaches it first,
 * is how two phones end up with different ideas of the membership and one of them silently
 * dropping the other's messages as coming from an outsider.
 *
 * This is deliberately *not* reachable through a group's invite. `rememberGroup` only ever
 * widens the membership it is told about, so an invite cannot express a departure however it is
 * phrased -- and making invites authoritative instead would mean a single late or partial invite
 * could evict somebody. A departure is its own envelope for that reason.
 */
object GroupDeparture {

    /** What a received departure should do to our copy of the group. */
    sealed interface Verdict {
        /** Remove [memberId] from the membership. */
        data class Remove(val memberId: String) : Verdict

        /** Do nothing, and why -- logged, never shown. */
        data class Refuse(val because: String) : Verdict
    }

    /**
     * Decides what to do with "[memberId] has left [info]", which arrived on the link of
     * [fromPeer] -- the gate's peer, never a name off the envelope.
     *
     * [localPeerId] is us. The rules, in the order they are checked:
     *
     *  - it must be a group; a topic has two people in it and leaving one is deleting it,
     *  - as that group's **host**, a member may only ever leave *itself*: taking a name from one
     *    member and applying it to another is how one member evicts another,
     *  - as a **member**, only our host may say so, because only the host is the source of
     *    membership for us at all,
     *  - somebody must actually be in the group to leave it, so a repeat is refused rather than
     *    applied twice,
     *  - and we never remove *ourselves* on somebody else's say-so: our own departure is
     *    `leftAt`, a decision this phone made, and a host that could clear it would be able to
     *    quietly put us back in a group we had left.
     */
    fun verdict(
        info: ConversationInfo?,
        fromPeer: String,
        memberId: String,
        localPeerId: String,
    ): Verdict {
        if (info == null) return Verdict.Refuse("a departure from a conversation we do not know")
        if (info.kind != ConversationKind.Group) return Verdict.Refuse("a departure from a ${info.kind}")
        if (memberId == localPeerId) return Verdict.Refuse("somebody else saying that we left")

        val weHost = info.ownerId == localPeerId
        if (weHost) {
            if (fromPeer != memberId) {
                return Verdict.Refuse("$fromPeer saying that $memberId left a group we host")
            }
        } else if (fromPeer != info.ownerId) {
            return Verdict.Refuse("$fromPeer, who is not the host, saying that $memberId left")
        }

        // The host is listed in `members` on a member's copy -- `rememberGroup` puts it there,
        // because its own messages must be accepted like anybody else's. So a departure naming
        // the host would pass every rule above and then remove the one peer the group is reached
        // through, leaving members who refuse the host's own messages as coming from an
        // outsider. A group whose host walks out needs an answer of its own (does it end, or
        // does somebody else take it over?); until there is one, this refuses rather than
        // half-applying it.
        if (memberId == info.ownerId) return Verdict.Refuse("the host of ${info.conversationId} leaving its own group")
        if (memberId !in info.members) return Verdict.Refuse("$memberId was not in the group")
        return Verdict.Remove(memberId)
    }
}
