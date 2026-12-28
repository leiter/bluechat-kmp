package com.bluechat.domain.interaction

import kotlinx.coroutines.flow.Flow

/**
 * The interaction log (M6 §7): events in, state out, and nothing in between that decides
 * anything. Who may write one is settled before this, at intake.
 */
interface InteractionStore {

    /**
     * Files one event. `false` if that conversation already had it, so a re-delivery is a
     * no-op rather than a second answer from the same person at a different time.
     */
    suspend fun record(conversationId: String, event: InteractionEvent): Boolean

    /** Every event in a conversation, for the rules to fold. */
    fun observe(conversationId: String): Flow<List<InteractionEvent>>

    suspend fun eventsIn(conversationId: String): List<InteractionEvent>
}
