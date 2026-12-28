package com.bluechat.domain.interaction

import kotlinx.serialization.json.JsonObject

/**
 * One interaction event as the rules see it (M6 §7).
 *
 * The wire envelope and the stored row both map to this, so the pure functions below know
 * nothing about either. [event] is kind-specific and deliberately still JSON here: a build that
 * does not know a kind, or a newer event within a kind it does know, must be able to keep it
 * rather than fail to read the conversation.
 */
data class InteractionEvent(
    val interactionId: String,
    val kind: String,
    /** The author, proven by the gate for a direct event and by its signature for a relayed one. */
    val senderId: String,
    /** Sender-assigned, unique per conversation: how a re-delivered event is dropped. */
    val messageId: String,
    /** The author's own clock. The only ordering two devices can agree on. */
    val sentAt: Long,
    val event: JsonObject,
) {
    companion object {
        /**
         * Events are ordered by the author's clock, and by [messageId] when two share a
         * millisecond -- not a tie-break anybody will notice, but it has to be the *same* one
         * on every device, or two phones shown the same events would disagree about which
         * answer was last.
         */
        val ORDER: Comparator<InteractionEvent> = compareBy({ it.sentAt }, { it.messageId })
    }
}
