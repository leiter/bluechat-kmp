package com.bluechat.presentation.navigation

import com.bluechat.domain.model.Conversation
import com.bluechat.domain.model.ConversationKind

/**
 * The navigation routes, and the two questions the adaptive layout asks about them: where a
 * conversation opens, and which conversation the open route shows (to highlight it in the
 * list beside it on a wide screen).
 */
object Routes {
    const val CONVERSATIONS = "conversations"
    const val DEVICES = "devices"
    /** `topic`, when present, opens a topic with that peer instead of the direct chat (M2). */
    const val CHAT = "chat/{deviceId}?topic={topic}"
    const val SERVER = "server"
    const val SERVER_CHAT = "server/chat/{clientId}?topic={topic}"
    const val BROADCAST = "server/broadcast"
    const val CONTACTS = "contacts"
    const val SETTINGS = "settings"
    const val BACKUP = "settings/backup"

    const val CHAT_ARG = "deviceId"
    const val SERVER_CHAT_ARG = "clientId"
    const val TOPIC_ARG = "topic"

    fun chat(deviceId: String, topic: String? = null) = "chat/$deviceId" + topicQuery(topic)
    fun serverChat(clientId: String, topic: String? = null) = "server/chat/$clientId" + topicQuery(topic)

    private fun topicQuery(topic: String?) = if (topic == null) "" else "?$TOPIC_ARG=$topic"

    /**
     * Where [conversation] opens. [serverSide] comes from
     * `ConversationsUiState.isServerSide`: a peer that dialled *us* is reachable only through
     * the peripheral role, so it opens the server's chat keyed on its transport address
     * (defect #19).
     */
    fun forConversation(conversation: Conversation, serverSide: Boolean): String {
        // A topic opens the same screen as the direct chat with its person, told which topic.
        val topic = conversation.conversationId.takeIf { conversation.kind == ConversationKind.Topic }
        return when {
            conversation.isGroup -> BROADCAST
            serverSide && conversation.peerTransportId != null -> serverChat(conversation.peerTransportId, topic)
            topic != null -> chat(conversation.peerId ?: conversation.peerTransportId ?: topic, topic)
            else -> chat(conversation.conversationId)
        }
    }

    /**
     * The conversation shown by [route] with its [argument], or `null` if the route is not a
     * chat. A client chat may be keyed on the conversation id (opened from the list) or on
     * the transport address (opened from the device picker); a server chat always on the
     * transport address. A [topic] in the route is the selection itself (M2).
     */
    fun selectedConversationId(
        route: String?,
        argument: String?,
        conversations: List<Conversation>,
        topic: String? = null,
    ): String? =
        if (topic != null && (route == CHAT || route == SERVER_CHAT)) topic else when (route) {
            BROADCAST -> conversations.firstOrNull { it.isGroup }?.conversationId
            CHAT -> argument?.let { id ->
                conversations.firstOrNull { it.conversationId == id }?.conversationId
                    ?: conversations.firstOrNull { !it.isGroup && it.peerTransportId == id }?.conversationId
            }
            SERVER_CHAT -> argument?.let { id ->
                conversations.firstOrNull { !it.isGroup && it.peerTransportId == id }?.conversationId
            }
            else -> null
        }
}
