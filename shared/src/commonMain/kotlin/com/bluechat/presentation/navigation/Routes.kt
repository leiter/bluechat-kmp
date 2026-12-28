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
    /**
     * Every one-to-one chat, in either BLE role (M4, design §4.6).
     *
     * The argument is a conversation id: the peer's stable identity whenever one is known, and
     * a transport address only when the chat was opened straight from the device picker or the
     * server's client list. `topic`, when present, opens a topic with that peer instead of the
     * direct chat (M2).
     *
     * There used to be a second route for a peer that had dialled us. One screen cannot be
     * wrong about which role reaches a peer; two could, and did, three times over (#19, #26,
     * #27). The role now lives on the contact and is read by [ChatViewModel] and
     * [com.bluechat.domain.messaging.MessageSender] alone.
     */
    const val CHAT = "chat/{deviceId}?topic={topic}"
    const val SERVER = "server"
    const val BROADCAST = "server/broadcast"
    const val NEW_GROUP = "conversations/new-group"
    const val NEW_TOPIC = "conversations/new-topic"
    /** M4 §4.3: adding people to a group we host. The argument is the group's id. */
    const val ADD_MEMBERS = "conversations/{groupId}/add-members"
    const val CONTACTS = "contacts"
    const val SETTINGS = "settings"
    const val BACKUP = "settings/backup"

    const val CHAT_ARG = "deviceId"
    const val GROUP_ARG = "groupId"
    const val TOPIC_ARG = "topic"

    fun addMembers(groupId: String) = "conversations/$groupId/add-members"

    fun chat(deviceId: String, topic: String? = null) = "chat/$deviceId" + topicQuery(topic)

    private fun topicQuery(topic: String?) = if (topic == null) "" else "?$TOPIC_ARG=$topic"

    /**
     * Where [conversation] opens: one chat route, whichever role reaches its peer.
     *
     * [serverSide] no longer picks a different screen. It still picks the *argument*: a peer
     * that dialled us is known to the server by the address its link is on, and a conversation
     * that has not learned an identity yet has nothing else to be opened by.
     */
    fun forConversation(conversation: Conversation, serverSide: Boolean): String {
        // A topic opens the same screen as the direct chat with its person, told which topic.
        val topic = conversation.conversationId.takeIf { conversation.kind == ConversationKind.Topic }
        return when {
            // A real group (M4). As a *member* it is mechanically a topic whose person is the
            // host: same screen, same link, same outbox, with the group's id on each message.
            // As its *host* there is no one person to open, so the screen is keyed on the group
            // itself and sends to every member.
            conversation.isGroup && conversation.hostId != null ->
                conversation.peerTransportId?.let { chat(it, conversation.conversationId) }
                    ?: chat(conversation.conversationId)
            // The pre-M4 broadcast thread has no membership and no host: nothing for the group
            // screen to resolve, so it keeps its own.
            conversation.isGroup -> BROADCAST
            serverSide && conversation.peerTransportId != null -> chat(conversation.peerTransportId, topic)
            topic != null -> chat(conversation.peerId ?: conversation.peerTransportId ?: topic, topic)
            else -> chat(conversation.conversationId)
        }
    }

    /**
     * The conversation shown by [route] with its [argument], or `null` if the route is not a
     * chat. A chat may be keyed on the conversation id (opened from the list) or on the
     * transport address (opened from the device picker or the server's client list). A
     * [topic] in the route is the selection itself (M2).
     */
    fun selectedConversationId(
        route: String?,
        argument: String?,
        conversations: List<Conversation>,
        topic: String? = null,
    ): String? =
        if (topic != null && route == CHAT) topic else when (route) {
            // By id, not `isGroup`: that was written when `broadcast` was the only group
            // there could be, and an M4 group is `isGroup` too -- so a list holding one first
            // highlighted the wrong row beside the open broadcast thread (two-pane only).
            BROADCAST -> conversations.firstOrNull { it.conversationId == Conversation.BROADCAST_ID }
                ?.conversationId
            CHAT -> argument?.let { id ->
                conversations.firstOrNull { it.conversationId == id }?.conversationId
                    ?: conversations.firstOrNull { !it.isGroup && it.peerTransportId == id }?.conversationId
            }
            else -> null
        }
}
