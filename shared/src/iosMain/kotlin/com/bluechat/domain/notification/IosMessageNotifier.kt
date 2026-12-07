package com.bluechat.domain.notification

import com.bluechat.data.ble.bleLog
import com.bluechat.domain.messaging.MessageSender
import com.bluechat.presentation.navigation.ConversationDeepLinks
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import platform.UserNotifications.UNNotificationActionOptionNone
import platform.UserNotifications.UNNotificationCategory
import platform.UserNotifications.UNNotificationCategoryOptionNone
import platform.UserNotifications.UNTextInputNotificationAction
import platform.UserNotifications.UNTextInputNotificationResponse
import platform.Foundation.NSUUID
import platform.UserNotifications.UNAuthorizationOptionAlert
import platform.UserNotifications.UNAuthorizationOptionBadge
import platform.UserNotifications.UNAuthorizationOptionSound
import platform.UserNotifications.UNMutableNotificationContent
import platform.UserNotifications.UNNotification
import platform.UserNotifications.UNNotificationDefaultActionIdentifier
import platform.UserNotifications.UNNotificationPresentationOptionBanner
import platform.UserNotifications.UNNotificationPresentationOptionList
import platform.UserNotifications.UNNotificationPresentationOptionSound
import platform.UserNotifications.UNNotificationPresentationOptions
import platform.UserNotifications.UNNotificationRequest
import platform.UserNotifications.UNNotificationResponse
import platform.UserNotifications.UNNotificationSound
import platform.UserNotifications.UNUserNotificationCenter
import platform.UserNotifications.UNUserNotificationCenterDelegateProtocol
import platform.darwin.NSObject

/**
 * iOS keeps one notification per message but groups them by conversation through
 * `threadIdentifier`, which is the platform's equivalent of Android's per-conversation
 * notification.
 *
 * Permission is requested when this is created, i.e. at app start through
 * `IncomingMessageCoordinator`, the same moment Android asks for `POST_NOTIFICATIONS`.
 *
 * This also installs the notification-center delegate (F2), which does two things:
 *  - **shows banners while the app is open.** Without a delegate iOS silently drops a
 *    notification for an app in the foreground, so a message for another conversation went
 *    unnoticed. The coordinator already skips the conversation that is on screen, so whatever
 *    reaches us here should be shown, the same as on Android.
 *  - **opens the conversation on tap**, by posting its id to [ConversationDeepLinks].
 *  - **answers a Reply** typed into the notification (E4), through [NotificationReplies]. iOS
 *    removes the notification when the reply is sent; one that did not go out is followed by a
 *    short notification saying so ([showReply]).
 *
 * The delegate has to be set before the app finishes launching, or a tap that cold-starts the
 * app is never delivered. That holds because Koin, and with it the coordinator and this class,
 * is started from the app delegate's `didFinishLaunchingWithOptions` (`iOSApp.swift`).
 */
class IosMessageNotifier(
    deepLinks: ConversationDeepLinks,
    /** Lazy: [NotificationReplies] itself needs this notifier. */
    replies: Lazy<NotificationReplies>,
) : MessageNotifier {

    private val center get() = UNUserNotificationCenter.currentNotificationCenter()

    // The notification center holds its delegate weakly, so this reference keeps it alive.
    private val delegate = NotificationDelegate(deepLinks, replies)

    init {
        center.delegate = delegate
        val reply = UNTextInputNotificationAction.actionWithIdentifier(
            identifier = REPLY_ACTION,
            title = "Reply",
            options = UNNotificationActionOptionNone,
            textInputButtonTitle = "Send",
            textInputPlaceholder = "Message",
        )
        center.setNotificationCategories(
            setOf(
                UNNotificationCategory.categoryWithIdentifier(
                    identifier = MESSAGE_CATEGORY,
                    actions = listOf(reply),
                    intentIdentifiers = emptyList<Any>(),
                    options = UNNotificationCategoryOptionNone,
                ),
            ),
        )
        center.requestAuthorizationWithOptions(
            UNAuthorizationOptionAlert or UNAuthorizationOptionSound or UNAuthorizationOptionBadge,
        ) { _, _ -> }
    }

    override fun showMessage(
        conversationId: String,
        senderName: String,
        text: String,
        timestamp: Long,
    ) {
        val content = UNMutableNotificationContent().apply {
            setTitle(senderName)
            setBody(text)
            setThreadIdentifier(conversationId)
            setCategoryIdentifier(MESSAGE_CATEGORY)
            setSound(UNNotificationSound.defaultSound)
        }
        val request = UNNotificationRequest.requestWithIdentifier(
            identifier = NSUUID().UUIDString,
            content = content,
            trigger = null,
        )
        center.addNotificationRequest(request, null)
    }

    override fun showReply(conversationId: String, text: String, outcome: MessageSender.Outcome) {
        val body = when (outcome) {
            MessageSender.Outcome.Sent -> return
            MessageSender.Outcome.Queued -> "Your reply “$text” is sent when the connection is back."
            MessageSender.Outcome.Failed -> "Your reply “$text” was not sent. Open the chat to try again."
            MessageSender.Outcome.Impossible -> "Cannot reply here. Open the chat to answer."
        }
        val content = UNMutableNotificationContent().apply {
            setTitle(if (outcome == MessageSender.Outcome.Queued) "Reply waiting" else "Reply not sent")
            setBody(body)
            setThreadIdentifier(conversationId)
        }
        center.addNotificationRequest(
            UNNotificationRequest.requestWithIdentifier(identifier = NSUUID().UUIDString, content = content, trigger = null),
            null,
        )
    }

    override fun cancel(conversationId: String) {
        center.getDeliveredNotificationsWithCompletionHandler { delivered ->
            val ids = delivered.orEmpty()
                .filterIsInstance<UNNotification>()
                .filter { it.request.content.threadIdentifier == conversationId }
                .map { it.request.identifier }
            if (ids.isNotEmpty()) center.removeDeliveredNotificationsWithIdentifiers(ids)
        }
    }

    private class NotificationDelegate(
        private val deepLinks: ConversationDeepLinks,
        private val replies: Lazy<NotificationReplies>,
    ) : NSObject(), UNUserNotificationCenterDelegateProtocol {
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)


        override fun userNotificationCenter(
            center: UNUserNotificationCenter,
            willPresentNotification: UNNotification,
            withCompletionHandler: (UNNotificationPresentationOptions) -> Unit,
        ) {
            withCompletionHandler(
                UNNotificationPresentationOptionBanner or
                    UNNotificationPresentationOptionList or
                    UNNotificationPresentationOptionSound,
            )
        }

        override fun userNotificationCenter(
            center: UNUserNotificationCenter,
            didReceiveNotificationResponse: UNNotificationResponse,
            withCompletionHandler: () -> Unit,
        ) {
            val conversationId = didReceiveNotificationResponse.notification.request.content.threadIdentifier
            val action = didReceiveNotificationResponse.actionIdentifier
            if (action == REPLY_ACTION && conversationId.isNotEmpty()) {
                val text = (didReceiveNotificationResponse as? UNTextInputNotificationResponse)?.userText.orEmpty()
                // iOS keeps a background app running until the handler is called.
                scope.launch {
                    runCatching { replies.value.reply(conversationId, text) }
                        .onFailure { bleLog("Notification", "reply failed: ${it.message}") }
                    withCompletionHandler()
                }
                return
            }
            if (action == UNNotificationDefaultActionIdentifier && conversationId.isNotEmpty()) {
                deepLinks.open(conversationId)
            }
            withCompletionHandler()
        }
    }

    private companion object {
        const val MESSAGE_CATEGORY = "message"
        const val REPLY_ACTION = "reply"
    }
}
