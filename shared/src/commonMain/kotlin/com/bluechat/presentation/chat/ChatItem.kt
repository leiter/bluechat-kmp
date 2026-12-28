package com.bluechat.presentation.chat

import com.bluechat.domain.interaction.VoteState
import com.bluechat.domain.model.ChatMessage

/**
 * One thing in the history: a message, or a vote's card (M6 §7, "one card per `interactionId`
 * at the position of its start").
 *
 * A vote is **not** a message with a card drawn on it. Its state comes from its events, which
 * keep arriving after the card appears -- a bubble is finished when it is stored, a card is
 * not -- and a vote carries no body, no delivery status and no read receipt. Giving them one
 * list and separate shapes is what keeps `ChatMessage` from growing fields that only ever
 * apply to one of them.
 */
sealed interface ChatItem {

    /** When it belongs in the history. The list is ordered by this and the days split on it. */
    val at: Long

    data class Message(val message: ChatMessage) : ChatItem {
        override val at: Long get() = message.timestamp
    }

    /**
     * @param at when the question was asked -- the author's clock, so the card sits where the
     *   conversation was at the time, even for a vote whose start arrived late over a relay.
     */
    data class Vote(val state: VoteState, override val at: Long) : ChatItem
}
