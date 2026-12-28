package com.bluechat.domain.group

import com.bluechat.domain.identity.LocalIdentity
import com.bluechat.domain.model.ConversationKind
import com.bluechat.domain.model.PeerProtocol
import com.bluechat.domain.repository.BleController
import com.bluechat.domain.repository.ConversationDirectory
import com.bluechat.domain.repository.PeerDirectory
import com.bluechat.data.ble.bleLog

/**
 * Leaving a group (M6).
 *
 * Two quite different acts share this door:
 *
 *  - **a member leaves**: it marks its own copy, tells the host, and the host tells the rest.
 *    The telling is best effort -- `leftAt` is this phone's decision and does not wait for a
 *    radio. A host that never hears keeps relaying to somebody who files nothing, which is
 *    wasteful and not wrong; the next connection tells it.
 *  - **a host leaves**: refused. See [Outcome.HostCannotLeave].
 */
class GroupLeaving(
    private val directory: ConversationDirectory,
    private val peers: PeerDirectory,
    private val client: BleController,
    private val identity: LocalIdentity,
) {

    sealed interface Outcome {
        /** We are out. [told] says whether the host heard it now or will hear it later. */
        data class Left(val told: Boolean) : Outcome

        /**
         * A host may not leave a group it hosts.
         *
         * The host is the relay, the spool and the read-count tally; there is no mechanism left
         * once it walks out. Worse, on a member's copy the host is *in* `members`
         * (`rememberGroup` puts it there so its own messages are accepted), so announcing a
         * host's departure would make every member drop the one peer the group is reached
         * through and then refuse the host's own messages as coming from an outsider -- the
         * group would break rather than end.
         *
         * The two alternatives were both rejected deliberately (2026-12-28): handing the role to
         * another member means a second peer becoming host, which §4.5 forbids on purpose
         * (`rememberGroup` keeps the host of a group it already knows, so a group cannot be
         * taken over); and ending it for everybody lets a host delete other people's history.
         * Deleting the conversation already does the useful part for the host itself.
         */
        data object HostCannotLeave : Outcome

        /** Not a group, not known, or we had already left it. */
        data class NotPossible(val because: String) : Outcome
    }

    suspend fun leave(conversationId: String): Outcome {
        val info = directory.find(conversationId)
            ?: return Outcome.NotPossible("we do not know $conversationId")
        if (info.kind != ConversationKind.Group) {
            return Outcome.NotPossible("a ${info.kind} is not left, it is deleted")
        }
        if (info.ownerId == identity.peerId) return Outcome.HostCannotLeave
        val host = info.ownerId ?: return Outcome.NotPossible("a group with no host")

        // Our own copy first, and only then the telling: leaving is a decision this phone has
        // made, and it must hold whether or not the host is reachable. `markLeft` reports no
        // rows when we had already left, which keeps `leftAt` the moment we went.
        if (!directory.markLeft(conversationId)) {
            return Outcome.NotPossible("we have already left $conversationId")
        }

        val told = tell(host, conversationId)
        bleLog("Group", "left $conversationId; host told: $told")
        return Outcome.Left(told)
    }

    /**
     * Tells the host, as its client.
     *
     * Not the role dance `MessageSender` does, because a group's host is always the phone in
     * Server Mode (§4.4) -- a member reaches it by dialling, never the other way round. If that
     * ever stops being true this is the first thing that breaks, which is why it is stated here
     * rather than assumed.
     */
    private suspend fun tell(host: String, conversationId: String): Boolean {
        if (peers.contactFor(host)?.supports(PeerProtocol.LEAVING) != true) {
            // An older host cannot be told. We have still left: it goes on relaying and we file
            // none of it, which from this phone's side is the same outcome.
            return false
        }
        return client.sendGroupLeave(conversationId, identity.peerId)
    }
}
