package com.bluechat.presentation.navigation

import com.bluechat.domain.model.Conversation

/**
 * The navigation routes, and the two questions the adaptive layout asks about them: where a
 * conversation opens, and which conversation the open route shows (to highlight it in the
 * list beside it on a wide screen).
 */
object Routes {
    const val CONVERSATIONS = "conversations"
    const val DEVICES = "devices"
    const val CHAT = "chat/{deviceId}"
    const val SERVER = "server"
    const val SERVER_CHAT = "server/chat/{clientId}"
    const val BROADCAST = "server/broadcast"
    const val CONTACTS = "contacts"
    const val SETTINGS = "settings"

    const val CHAT_ARG = "deviceId"
    const val SERVER_CHAT_ARG = "clientId"

    fun chat(deviceId: String) = "chat/$deviceId"
    fun serverChat(clientId: String) = "server/chat/$clientId"

    /**
     * Where [conversation] opens. [serverSide] comes from
     * `ConversationsUiState.isServerSide`: a peer that dialled *us* is reachable only through
     * the peripheral role, so it opens the server's chat keyed on its transport address
     * (defect #19).
     */
    fun forConversation(conversation: Conversation, serverSide: Boolean): String = when {
        conversation.isGroup -> BROADCAST
        serverSide && conversation.peerTransportId != null -> serverChat(conversation.peerTransportId)
        else -> chat(conversation.conversationId)
    }

    /**
     * The conversation shown by [route] with its [argument], or `null` if the route is not a
     * chat. A client chat may be keyed on the conversation id (opened from the list) or on
     * the transport address (opened from the device picker); a server chat always on the
     * transport address.
     */
    fun selectedConversationId(route: String?, argument: String?, conversations: List<Conversation>): String? =
        when (route) {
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
