package com.bluechat.testing

import com.bluechat.domain.interaction.InteractionEvent
import com.bluechat.domain.interaction.InteractionStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map

/**
 * The interaction log in memory, keeping the one rule the real one has: a conversation does not
 * take the same message id twice.
 */
class InMemoryInteractionStore : InteractionStore {

    private val rows = MutableStateFlow<List<Pair<String, InteractionEvent>>>(emptyList())

    /** Everything filed, for a test to read without a conversation in mind. */
    val all: List<Pair<String, InteractionEvent>> get() = rows.value

    override suspend fun record(conversationId: String, event: InteractionEvent): Boolean {
        if (rows.value.any { (id, e) -> id == conversationId && e.messageId == event.messageId }) {
            return false
        }
        rows.value = rows.value + (conversationId to event)
        return true
    }

    override fun observe(conversationId: String): Flow<List<InteractionEvent>> =
        rows.map { all -> all.filter { it.first == conversationId }.map { it.second }.ordered() }

    override suspend fun eventsIn(conversationId: String): List<InteractionEvent> =
        rows.value.filter { it.first == conversationId }.map { it.second }.ordered()

    private fun List<InteractionEvent>.ordered() = sortedWith(InteractionEvent.ORDER)
}
