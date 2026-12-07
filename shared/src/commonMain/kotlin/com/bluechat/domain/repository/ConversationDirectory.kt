package com.bluechat.domain.repository

import com.bluechat.domain.model.ConversationInfo

/**
 * Topics and groups: which conversations exist beyond the direct chat with each person, who
 * is in them and what they are called (M2).
 *
 * Separate from [ConversationRepository], which holds what the *user* sets on a conversation
 * (pinned, muted, archived). This holds what the conversation *is*, partly learned from peers.
 * A direct chat has no entry: its id is the peer id and there is nothing else to know.
 */
interface ConversationDirectory {

    /** The topic or group [conversationId] names, or `null` for a direct chat or an unknown id. */
    suspend fun find(conversationId: String): ConversationInfo?

    /** Starts a topic with [peerId], owned by us ([localPeerId]). Returns it with its new id. */
    suspend fun createTopic(peerId: String, localPeerId: String, title: String?): ConversationInfo

    /**
     * Records a topic a peer opened with us, learned from its first message. [peerId] created
     * it and is its only other member. Does nothing if [conversationId] is already known.
     */
    suspend fun rememberTopic(conversationId: String, peerId: String)
}
