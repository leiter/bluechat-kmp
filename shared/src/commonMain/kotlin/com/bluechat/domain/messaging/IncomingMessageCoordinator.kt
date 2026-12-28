package com.bluechat.domain.messaging

import kotlin.uuid.Uuid
import com.bluechat.data.ble.bleLog
import com.bluechat.data.conversation.GroupReadTally
import com.bluechat.domain.group.GroupDeparture
import com.bluechat.domain.conversation.GroupInvites
import com.bluechat.domain.identity.LocalIdentity
import com.bluechat.domain.repository.ConversationDirectory
import com.bluechat.domain.interaction.InteractionEvent
import com.bluechat.domain.interaction.InteractionStore
import com.bluechat.domain.model.ConversationInfo
import com.bluechat.domain.model.ConversationKind
import com.bluechat.domain.model.ChatMessage
import com.bluechat.domain.model.DeliveryStatus
import com.bluechat.domain.model.PeerMessage
import com.bluechat.domain.notification.ConversationVisibility
import com.bluechat.domain.notification.MessageNotifier
import com.bluechat.domain.repository.BleController
import com.bluechat.domain.repository.BlePeripheralServer
import com.bluechat.domain.repository.ChatRepository
import com.bluechat.domain.repository.ConversationRepository
import com.bluechat.domain.repository.PeerDirectory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.onEach
import kotlin.time.Clock

/**
 * Owns the one and only subscription to inbound traffic, in both BLE roles.
 *
 * Previously each chat ViewModel subscribed in its own `init`, so a message was only stored
 * (and only raised a notification) while that exact conversation was on screen. Because the
 * underlying [kotlinx.coroutines.flow.MutableSharedFlow] has no replay buffer, anything that
 * arrived while the app was backgrounded, on the device list, or in a different conversation
 * was dropped on the floor and lost permanently.
 *
 * This collector is started once at app launch and lives for the whole process, so every
 * inbound message is persisted exactly once. ViewModels now only *read* from the database.
 *
 * It is also the one place that decides whether a message raises a notification (E4): not
 * for a blocked sender, a muted conversation, or the conversation currently on screen.
 *
 * @param scope where the process-wide collectors run. Overridable for tests.
 */
class IncomingMessageCoordinator(
    private val server: BlePeripheralServer,
    private val bleController: BleController,
    private val chatRepository: ChatRepository,
    private val peerDirectory: PeerDirectory,
    private val messageNotifier: MessageNotifier,
    private val conversationRepository: ConversationRepository,
    private val conversationVisibility: ConversationVisibility,
    private val conversationDirectory: ConversationDirectory,
    /** M4 step 4: the host's tally of who has read what in the groups it hosts. */
    private val groupReads: GroupReadTally,
    private val groupInvites: GroupInvites,
    /** M6 §7: where an interaction's events are filed. */
    private val interactions: InteractionStore,
    private val identity: LocalIdentity,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
) : MessageIntake {
    private var started = false

    private val _lastError = MutableStateFlow<String?>(null)

    /**
     * The most recent failure to process an inbound message, or `null` if there has been none.
     * The message that failed is lost; later ones are still processed. Kept until the next
     * failure rather than cleared on success, so a one-off error does not vanish unseen. The
     * chat list shows it as a banner until the user dismisses it.
     */
    override val lastError: StateFlow<String?> = _lastError.asStateFlow()

    fun start() {
        if (started) return
        started = true

        // Both roles produce the same domain type, so they can share one handler. A device can
        // be acting as server and client at the same time.
        //
        // The role is carried alongside the message because two decisions depend on it: only
        // the server keeps a group thread, and the role a peer was last reached in is recorded
        // on its contact so the chat list can open a screen that can actually send (#19).
        // See [handle].
        merge(
            server.incomingMessages.map { it to Role.SERVER },
            bleController.incomingMessages.map { it to Role.CLIENT },
        )
            // Each message is handled on its own: a failure (say, a database error) loses that
            // one message, is reported, and the next one is processed as normal. This used to
            // be a `.catch {}` at the end of the chain, which looks like it keeps the collector
            // alive but in fact completes the flow, so after the first exception nothing was
            // stored or notified again until the app restarted.
            .onEach { (message, role) ->
                try {
                    handle(message, role)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    _lastError.value = "Could not process an incoming message: ${e.message ?: e::class.simpleName}"
                }
            }
            .launchIn(scope)

        // Opening a conversation clears its notification: the user is now reading it.
        conversationVisibility.visible
            .filterNotNull()
            .onEach(messageNotifier::cancel)
            .launchIn(scope)
    }

    private enum class Role { SERVER, CLIENT }

    private suspend fun handle(message: PeerMessage, role: Role) {
        when (message) {
            is PeerMessage.Profile -> {
                // Identity announcement: from here on this peer's messages land in a
                // conversation keyed on who they are, not on the address they arrived from.
                peerDirectory.remember(
                    peerId = message.peerId,
                    transportId = message.transportId,
                    reachedAsServer = role == Role.SERVER,
                    displayName = message.displayName,
                )
                peerDirectory.recordProtocol(message.peerId, message.protocol)
                if (role == Role.CLIENT) catchUpOnGroupsHostedBy(message.peerId)
                // M4 §4.3: tell it what our topics with it are called. Either role: a topic
                // belongs to whoever made it, which may be the phone that dialled.
                nameOurTopicsWith(message.peerId, role)
                // The other half (M4 §4.5): as a host, tell this peer about the groups it is
                // in. Every time it connects, not only when the group is made -- a group is
                // usually made while most of its members are nowhere near.
                if (role == Role.SERVER) {
                    inviteToGroupsWeHost(message.peerId)
                    // And bring its own messages' read counts up to date: a count is sent
                    // once, when the read arrives, so an author that was away then kept a
                    // tally that was wrong until it sent something else.
                    resendGroupReadCounts(message.peerId)
                }
            }

            is PeerMessage.Interaction -> {
                val conversationId = conversationFor(message)
                if (conversationId != null) {
                    interactions.record(
                        conversationId = conversationId,
                        event = InteractionEvent(
                            interactionId = message.interactionId,
                            kind = message.kind,
                            senderId = message.peerId,
                            messageId = message.messageId,
                            sentAt = message.sentAt,
                            event = message.event,
                        ),
                    )
                }
            }

            is PeerMessage.ConversationUpdate -> {
                // What a topic of theirs is called. The owner is the link's peer and nothing
                // else, so this can name one of theirs and never one of ours.
                conversationDirectory.nameTopic(
                    conversationId = message.conversationId,
                    ownerId = message.peerId,
                    title = message.title,
                )
            }

            is PeerMessage.GroupLeave -> {
                // The rules live in `GroupDeparture`, not here: who may say this differs by
                // whether we host the group, and getting it wrong lets one member evict
                // another. `message.peerId` is the gate's peer, never a name off the envelope.
                val info = conversationDirectory.find(message.conversationId)
                when (val verdict = GroupDeparture.verdict(info, message.peerId, message.memberId, identity.peerId)) {
                    is GroupDeparture.Verdict.Refuse ->
                        bleLog("Intake", "dropped a departure: ${verdict.because}")

                    is GroupDeparture.Verdict.Remove -> {
                        conversationDirectory.removeMember(message.conversationId, verdict.memberId)
                        // As the host we are the only one who can tell the rest, and they need
                        // telling or they keep accepting the leaver as a member -- and keep
                        // being told a read count out of a denominator that counts them.
                        if (info?.ownerId == identity.peerId) {
                            server.announceDeparture(message.conversationId, verdict.memberId)
                        }
                    }
                }
            }

            is PeerMessage.GroupInvite -> {
                // Only from the host itself: the gate proved whose link this is, and the
                // invite names no other host. A peer can enrol us only in a group of its own.
                // Whether this is news has to be settled before recording it.
                val isNew = conversationDirectory.find(message.conversationId) == null
                conversationDirectory.rememberGroup(
                    conversationId = message.conversationId,
                    hostId = message.peerId,
                    title = message.title,
                    members = message.members,
                )
                // A group we have just heard of is caught up on *here*, because the two halves
                // run off different profiles -- we ask when the host's arrives, the host
                // invites when ours does -- so by now the asking has happened and skipped a
                // group it did not yet know (found on the devices: the tablet learned the
                // group and received nothing that had been said in it).
                //
                // Only when it is new. A group we already knew was covered by that earlier
                // ask, and asking twice has both requests go out before either answer is
                // filed, so the watermark stops neither and every message arrives twice.
                if (isNew && role == Role.CLIENT) catchUpOn(message.conversationId)
            }

            is PeerMessage.ReadReceipt -> {
                // A receipt naming a group is a member telling its host, and is counted rather
                // than applied: our own copy of somebody else's message has no "Read" to set,
                // and one member reading is not the group having read (M4 step 4).
                if (message.conversationId != null) {
                    countGroupRead(message.conversationId, message.messageId, message.peerId)
                } else {
                    // Process-wide on purpose: a receipt can arrive long after the sender
                    // closed the conversation, and the status must still be recorded.
                    chatRepository.updateMessageStatusByUuid(
                        messageUuid = message.messageId,
                        status = DeliveryStatus.Read,
                        readAt = Clock.System.now().toEpochMilliseconds(),
                    )
                }
            }

            is PeerMessage.GroupRead -> {
                // The host's arithmetic about a message of ours. Taken as given: see
                // [GroupReadTally] for why a count and not the receipts themselves.
                chatRepository.setGroupReadCount(
                    messageUuid = message.messageId,
                    readers = message.readers,
                    members = message.members,
                )
            }

            is PeerMessage.Typing -> {
                // Transient and only meaningful on screen; ChatViewModel handles it. Nothing
                // to persist, and deliberately no notification.
            }

            is PeerMessage.Text -> {
                // No name to offer here, so an already-announced one is preserved.
                peerDirectory.remember(
                    peerId = message.peerId,
                    transportId = message.transportId,
                    reachedAsServer = role == Role.SERVER,
                )
                val sender = peerDirectory.contactFor(message.peerId)

                // Blocking is enforced here, at the single process-wide entry point, rather
                // than in the UI: a blocked contact's message must not be stored, must not be
                // notified, and must not quietly appear in history later. Their lastSeenAt is
                // still updated above, which is what lets B3 show "last tried to reach you".
                if (sender?.isBlocked == true) return

                val conversationId = conversationFor(message) ?: return
                val isNew = store(conversationId, message.body, message.messageId, senderId = message.peerId)

                // M4 (D3): remember how far this group has got, in the author's clock, so the
                // next catch-up asks the host only for what came after it. Harmless for a
                // direct chat or a topic, which never ask. Moved even for a message we already
                // had: arriving twice is itself a sign the watermark was behind.
                if (message.conversationId != null) {
                    conversationDirectory.advanceCatchUp(conversationId, message.sentAt)
                }

                // A re-delivery. Already filed and already announced, and a second
                // notification for a message the user has read is the visible half of this.
                if (!isNew) return

                // Mirror into the group thread so Server Mode's Group Chat shows the
                // conversation, not just our own outgoing broadcasts.
                //
                // Server role only (defect #14). The mirror used to run for both roles, which
                // stored every inbound message twice on a client -- harmless while the client
                // had no Group Chat screen to show it, but it was always a duplicate row, and
                // once the chat list became the home screen it surfaced as a phantom "Group
                // Chat" conversation on a device that has no group.
                //
                // Direct messages only (M2): a topic is a conversation of its own, not part of
                // the group.
                if (role == Role.SERVER && message.conversationId == null) {
                    store(BROADCAST_DEVICE_ID, message.body, message.messageId, senderId = message.peerId)
                }
                notify(conversationId, sender?.displayName ?: "Unknown", message.body)
            }
        }
    }

    private suspend fun notify(conversationId: String, senderName: String, text: String) {
        // Already on screen: the message is visible, so a notification would only interrupt.
        if (conversationVisibility.visible.value == conversationId) return
        if (conversationRepository.isMuted(conversationId)) return
        messageNotifier.showMessage(
            conversationId = conversationId,
            senderName = senderName,
            text = text,
            timestamp = Clock.System.now().toEpochMilliseconds(),
        )
    }

    /**
     * Where [message] belongs (M2), or `null` to drop it.
     *
     * No conversation id: the direct chat with the sender, keyed on its peer id, as every
     * build before M2 sends. A known topic: only from one of its members -- an id is not a
     * key, and anyone else naming it is not let in. Groups by id arrive with M4; until then
     * anything addressed to one is dropped.
     *
     * An id we have never seen is a topic the sender just opened with us, recorded with the
     * sender as its owner and only other member -- but only if it *could* be a topic id.
     * The id arrives over the air, and conversation ids share one namespace: a direct chat's
     * id is its peer's id. Taken at its word, a peer naming another contact's id would write
     * into our direct chat with *them* (and, with no row there yet, turn it into a topic).
     * So it must be a UUID, as every topic id is, and must not name a contact.
     */
    /**
     * Whether [author] may put something into the conversation [info] describes.
     *
     * Membership is settled here, not in the gate: the gate proved who *wrote* it, which for a
     * relayed group message is not the peer it arrived from (M4, D10). This is the only thing
     * standing between a group and a stranger. One rule, because a text and an interaction
     * event are the same question -- two copies of it would be one copy to get wrong.
     */
    private fun mayWriteTo(info: ConversationInfo, author: String): Boolean =
        author in info.members &&
            (info.kind == ConversationKind.Topic || info.kind == ConversationKind.Group)

    /**
     * Which conversation an interaction event belongs to, or null if it may not be filed.
     *
     * Unlike a text, an event **cannot create a conversation**. A vote is a view over a
     * conversation that already exists; a build that let one conjure a topic would let a
     * stranger start a chat by voting in it.
     */
    private suspend fun conversationFor(message: PeerMessage.Interaction): String? {
        val id = message.conversationId ?: return message.peerId
        val info = conversationDirectory.find(id)
        if (info == null) {
            bleLog("Intake", "dropped an interaction event for unknown conversation $id")
            return null
        }
        if (!mayWriteTo(info, message.peerId)) {
            bleLog("Intake", "dropped an interaction event for ${info.kind} $id from a non-member")
            return null
        }
        return id
    }

    private suspend fun conversationFor(message: PeerMessage.Text): String? {
        val id = message.conversationId ?: return message.peerId
        val info = conversationDirectory.find(id)
        if (info != null) {
            // Membership is settled here, not in the gate: the gate proved who *wrote* a
            // message, which for a relayed group message is not the peer it arrived from (M4,
            // D10). This is the only thing standing between a group and a stranger's message.
            if (mayWriteTo(info, message.peerId)) return id
            bleLog("Intake", "dropped a message for ${info.kind} $id from a non-member")
            return null
        }
        if (runCatching { Uuid.parse(id) }.isFailure || peerDirectory.contactFor(id) != null) {
            bleLog("Intake", "dropped a message naming $id, which cannot be a new topic")
            return null
        }
        conversationDirectory.rememberTopic(id, message.peerId)
        return id
    }

    /**
     * Records a member's read of a group message we host, and tells the author the new count.
     *
     * The author is told directly when it is connected, and not at all when it is not: nothing
     * re-sends a count, so an author that was away sees the message stay at its last known
     * tally. Recorded here rather than left out, because the alternative -- the author asking
     * -- is a round trip for a number that is only ever decoration.
     *
     * A count about **our own** message never goes on the wire; it is written straight in.
     */
    private suspend fun countGroupRead(conversationId: String, messageUuid: String, reader: String) {
        val counted = runCatching { groupReads.record(conversationId, messageUuid, reader) }
            .getOrNull() ?: return
        if (counted.author == identity.peerId) {
            chatRepository.setGroupReadCount(messageUuid, counted.readers, counted.members)
            return
        }
        runCatching {
            server.sendGroupRead(
                peerId = counted.author,
                conversationId = conversationId,
                messageId = messageUuid,
                readers = counted.readers,
                members = counted.members,
            )
        }
    }

    /**
     * Tells a peer which of our groups it is in, now that it is here to be told (M4 §4.5).
     *
     * Sent on every connection rather than once at creation. A group is made from a list of
     * contacts, most of whom are not connected at that moment, and an invite that went out
     * only then would reach nobody -- leaving a group whose members never learn they are in
     * it, which is the same as no group at all.
     *
     * Repeats are harmless: `rememberGroup` keeps the group it already has and only widens the
     * membership.
     */
    /**
     * Tells [peerId] what the topics **we** own with it are called (M4 §4.3).
     *
     * On every connection rather than only when the topic is made, for the same reason as a
     * group's invite: a topic can be started with somebody who is not nearby, and a name that
     * arrives nowhere leaves them with a second row labelled with our name and nothing else
     * (#43).
     */
    private suspend fun nameOurTopicsWith(peerId: String, role: Role) {
        runCatching {
            conversationDirectory.topicsWeOwnWith(peerId)
                .filter { it.title != null }
                .forEach { topic ->
                    if (role == Role.SERVER) {
                        server.sendConversationUpdate(peerId, topic.conversationId, topic.title)
                    } else {
                        bleController.sendConversationUpdate(topic.conversationId, topic.title)
                    }
                }
        }
    }

    private suspend fun inviteToGroupsWeHost(peerId: String) {
        runCatching { groupInvites.announceTo(peerId) }
    }

    /**
     * Tells [peerId] what its own group messages' read counts are now (M4 §4.4 step 4).
     *
     * Only as the host, and only for groups this phone hosts -- [GroupReadTally.countsOwedTo]
     * asks that. Best effort like the rest of it: a send that fails is tried again on the
     * next connection, and the message keeps the last tally its author heard until then.
     */
    private suspend fun resendGroupReadCounts(peerId: String) {
        runCatching {
            groupReads.countsOwedTo(peerId).forEach { owed ->
                server.sendGroupRead(
                    peerId = peerId,
                    conversationId = owed.conversationId,
                    messageId = owed.messageUuid,
                    readers = owed.readers,
                    members = owed.members,
                )
            }
        }
    }

    /**
     * Asks a host, now that a link to it is up, for everything we missed in the groups it hosts
     * (M4 §4.4 step 3, D3).
     *
     * Only as the central: a group's host is the phone in Server Mode, so a member always
     * reaches it as a client. [Role.SERVER] here would mean the host dialled *us*, which is a
     * different group -- one of ours -- with nothing to ask about.
     *
     * Best effort, and one group at a time. There is nothing to retry: a link that drops part
     * way is caught up on the next one, because the watermark only moves when a message is
     * actually stored.
     */
    private suspend fun catchUpOnGroupsHostedBy(hostId: String) {
        val groups = runCatching { conversationDirectory.groupsToCatchUpOn() }
            .getOrElse { return }
        for (group in groups.filter { it.hostId == hostId }) {
            runCatching { bleController.sendGroupSync(group.conversationId, group.since) }
        }
    }

    /** Asks for one group's backlog, from wherever its watermark stands. */
    private suspend fun catchUpOn(conversationId: String) {
        val group = runCatching { conversationDirectory.groupsToCatchUpOn() }
            .getOrElse { return }
            .firstOrNull { it.conversationId == conversationId }
            ?: return
        runCatching { bleController.sendGroupSync(group.conversationId, group.since) }
    }

    /** @return false when this conversation already had the message: a re-delivery. */
    private suspend fun store(
        conversationId: String,
        text: String,
        messageId: String,
        senderId: String,
    ): Boolean =
        chatRepository.insertIncomingMessage(
            ChatMessage(
                conversationId = conversationId,
                senderId = senderId,
                message = text,
                isFromLocalUser = false,
                timestamp = Clock.System.now().toEpochMilliseconds(),
                // Kept so the read receipt we later send can name this exact message.
                messageUuid = messageId,
            )
        )

    companion object {
        /** Conversation id for the server's Group Chat thread. */
        const val BROADCAST_DEVICE_ID = "broadcast"
    }
}
