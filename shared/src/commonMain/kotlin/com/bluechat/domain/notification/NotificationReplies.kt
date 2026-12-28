package com.bluechat.domain.notification

import com.bluechat.domain.identity.IdentityReplaced
import com.bluechat.domain.messaging.MessageSender
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * A reply typed into a message notification (E4), without opening the app. Both platforms
 * hand the text here: Android's reply action, iOS's text-input action. It is sent like one
 * typed into the chat (stored, then sent or queued), and the notification is told how it went.
 */
class NotificationReplies(
    private val sender: MessageSender,
    private val notifier: MessageNotifier,
    /** Set once this process may no longer act as its identity (`RunningIdentity`). */
    private val identityReplaced: StateFlow<IdentityReplaced?> = MutableStateFlow(null),
) {
    suspend fun reply(conversationId: String, text: String): MessageSender.Outcome {
        // A notification outlives the conversation it came from: replying after the identity
        // was removed would store a message under the old one.
        val outcome = if (identityReplaced.value != null) {
            MessageSender.Outcome.Failed
        } else {
            sender.reply(conversationId, text.trim())
        }
        notifier.showReply(conversationId, text.trim(), outcome)
        return outcome
    }
}
