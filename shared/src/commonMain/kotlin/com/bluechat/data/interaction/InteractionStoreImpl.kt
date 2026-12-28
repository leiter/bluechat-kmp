package com.bluechat.data.interaction

import com.bluechat.data.db.InteractionEventDao
import com.bluechat.data.db.InteractionEventEntity
import com.bluechat.domain.interaction.InteractionEvent
import com.bluechat.domain.interaction.InteractionStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

class InteractionStoreImpl(
    private val dao: InteractionEventDao,
    private val json: Json = Json,
) : InteractionStore {

    override suspend fun record(conversationId: String, event: InteractionEvent): Boolean =
        dao.insert(
            InteractionEventEntity(
                conversationId = conversationId,
                interactionId = event.interactionId,
                kind = event.kind,
                senderId = event.senderId,
                messageId = event.messageId,
                sentAt = event.sentAt,
                event = json.encodeToString(JsonObject.serializer(), event.event),
            )
        ) != -1L

    override fun observe(conversationId: String): Flow<List<InteractionEvent>> =
        dao.observeFor(conversationId).map { rows -> rows.map(::toEvent) }

    override suspend fun eventsIn(conversationId: String): List<InteractionEvent> =
        dao.eventsFor(conversationId).map(::toEvent)

    private fun toEvent(row: InteractionEventEntity) = InteractionEvent(
        interactionId = row.interactionId,
        kind = row.kind,
        senderId = row.senderId,
        messageId = row.messageId,
        sentAt = row.sentAt,
        // A body we cannot read is an empty one: the rules then ignore the event, which is what
        // they do with an unknown type anyway. Throwing here would take the conversation down.
        event = runCatching { json.decodeFromString(JsonObject.serializer(), row.event) }
            .getOrElse { JsonObject(emptyMap()) },
    )
}
