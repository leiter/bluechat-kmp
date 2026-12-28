package com.bluechat.domain.interaction

import kotlinx.serialization.json.JsonObject

/**
 * One interaction event before it is addressed to anybody (M6 §7).
 *
 * One object rather than five arguments, because every transport forwards it and a forwarding
 * mistake in one of them is invisible until it is on a phone -- `ConversationUpdate` needed
 * each of its three transports audited by hand for exactly that.
 *
 * [conversationId] follows `Envelope.Text`'s rule: null for the direct chat with the peer.
 */
data class InteractionDraft(
    val conversationId: String?,
    val interactionId: String,
    val kind: String,
    /** Sender-assigned, so a re-delivery is dropped. */
    val messageId: String,
    /**
     * The author's clock, fixed **here** and not in the transport.
     *
     * Our own copy of an event and the copy the others get must be the same event: the
     * signature covers `sentAt`, and the rules order by it. A transport stamping its own would
     * put our answer at a different moment from everybody else's view of it.
     */
    val sentAt: Long,
    val event: JsonObject,
)
