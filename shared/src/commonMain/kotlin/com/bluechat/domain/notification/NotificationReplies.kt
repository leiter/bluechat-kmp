package com.bluechat.domain.notification

import com.bluechat.domain.messaging.MessageSender

/**
 * A reply typed into a message notification (E4), without opening the app. Both platforms
 * hand the text here: Android's reply action, iOS's text-input action. It is sent like one
 * typed into the chat (stored, then sent or queued), and the notification is told how it went.
 */
class NotificationReplies(
    private val sender: MessageSender,
    private val notifier: MessageNotifier,
) {
    suspend fun reply(conversationId: String, text: String): MessageSender.Outcome {
        val outcome = sender.reply(conversationId, text.trim())
        notifier.showReply(conversationId, text.trim(), outcome)
        return outcome
    }
}
