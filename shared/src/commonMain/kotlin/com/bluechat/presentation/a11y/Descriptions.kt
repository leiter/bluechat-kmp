package com.bluechat.presentation.a11y

import com.bluechat.domain.model.ChatMessage
import com.bluechat.domain.model.ConnectionState
import com.bluechat.domain.model.DeliveryStatus
import com.bluechat.domain.model.ServerState
import com.bluechat.util.SignalStrength

/*
 * What screen readers (TalkBack, VoiceOver) say for things that are drawn rather than
 * written: a coloured dot, a tick, a bubble's side of the screen. Plain functions, so the
 * wording is unit-tested (DescriptionsTest) and the same on both platforms.
 */

/** The words for a delivery state, spoken always and shown next to the icon where it matters. */
/**
 * M4 §4.4 step 4: how many members have read a group message.
 *
 * "Read by 2 of 3" rather than "2/3", because this is read aloud as well as shown, and a
 * slash is not a word. "Read by everyone" when they all have: the number is still on screen
 * beside the tick, so nothing depends on the wording alone.
 */
fun groupReadLabel(readers: Int, members: Int): String = when {
    members <= 0 -> "Sent"
    readers <= 0 -> "Read by nobody yet"
    readers >= members -> "Read by everyone"
    else -> "Read by $readers of $members"
}

fun deliveryStatusLabel(status: DeliveryStatus): String = when (status) {
    DeliveryStatus.Queued -> "Queued"
    DeliveryStatus.Sending -> "Sending"
    DeliveryStatus.Sent -> "Sent"
    DeliveryStatus.Delivered -> "Delivered"
    DeliveryStatus.Read -> "Read"
    DeliveryStatus.Failed -> "Failed"
}

/**
 * One message as a single spoken unit: who, when, what, and for our own messages how far it
 * got. The bubble's colour and side say "you" and the ticks say "read" only to sighted users.
 *
 * [time] is already formatted (empty when the message has no timestamp), which keeps this
 * free of the platform clock.
 */
fun describeMessage(message: ChatMessage, senderName: String?, time: String): String = buildString {
    append(if (message.isFromLocalUser) "You" else senderName?.takeIf { it.isNotBlank() } ?: "Them")
    if (time.isNotEmpty()) append(", ").append(time)
    append(": ").append(message.message)
    if (message.isFromLocalUser) {
        // A group message's bubble shows the read count in place of the tick, so the spoken
        // version has to say the same thing. It said "Sent" while the screen said "Read by 1
        // of 2" (found on a device).
        val readers = message.groupReaders
        val members = message.groupMembers
        val status = if (readers != null && members != null) {
            groupReadLabel(readers, members)
        } else {
            deliveryStatusLabel(message.deliveryStatus)
        }
        append(". ").append(status).append('.')
    }
}

fun connectionStateLabel(state: ConnectionState): String = when (state) {
    ConnectionState.Connected -> "Connected"
    ConnectionState.Connecting -> "Connecting…"
    ConnectionState.Disconnecting -> "Disconnecting…"
    ConnectionState.Reconnecting -> "Reconnecting…"
    ConnectionState.Disconnected -> "Not connected"
}

/** M3: whether the chat's peer proved who it is. */
fun peerIdentityLabel(identity: com.bluechat.presentation.chat.PeerIdentity): String = when (identity) {
    com.bluechat.presentation.chat.PeerIdentity.Encrypted -> "Encrypted"
    com.bluechat.presentation.chat.PeerIdentity.Verified -> "Verified, not encrypted"
    com.bluechat.presentation.chat.PeerIdentity.Unverified -> "Unverified"
}

fun serverStateLabel(state: ServerState): String = when (state) {
    ServerState.Advertising -> "Running: others can find you"
    ServerState.WaitingForBluetooth -> "Waiting for Bluetooth"
    ServerState.Error -> "Stopped by an error"
    ServerState.Idle -> "Stopped"
}

fun signalStrengthLabel(strength: SignalStrength): String = when (strength) {
    SignalStrength.Excellent -> "Signal excellent"
    SignalStrength.Good -> "Signal good"
    SignalStrength.Fair -> "Signal fair"
    SignalStrength.Poor -> "Signal poor"
    SignalStrength.None -> "No signal"
}

fun unreadLabel(count: Int): String = if (count == 1) "1 unread message" else "$count unread messages"

/**
 * A vote as one sentence (M6 step 1).
 *
 * The card's own words are a question and a score read as separate items, which says much less
 * than a sentence; and the rule from #41 applies here too -- what is spoken has to match what is
 * shown, so the tally and the closed state are both in it.
 */
fun describeVote(state: com.bluechat.domain.interaction.VoteState, mine: com.bluechat.domain.interaction.Choice?): String =
    buildString {
        append("Vote. ").append(state.question ?: "No question yet").append(". ")
        if (state.voted == 0) {
            append("No answers yet")
        } else {
            append(state.yes).append(" yes, ").append(state.no).append(" no")
        }
        mine?.let { append(". You voted ").append(if (it == com.bluechat.domain.interaction.Choice.Yes) "yes" else "no") }
        if (state.isClosed) append(". Closed")
        append(".")
    }
