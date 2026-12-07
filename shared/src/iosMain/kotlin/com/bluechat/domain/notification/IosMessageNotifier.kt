package com.bluechat.domain.notification

import com.bluechat.presentation.navigation.ConversationDeepLinks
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
 *
 * The delegate has to be set before the app finishes launching, or a tap that cold-starts the
 * app is never delivered. That holds because Koin, and with it the coordinator and this class,
 * is started from the app delegate's `didFinishLaunchingWithOptions` (`iOSApp.swift`).
 */
class IosMessageNotifier(
    deepLinks: ConversationDeepLinks,
) : MessageNotifier {

    private val center get() = UNUserNotificationCenter.currentNotificationCenter()

    // The notification center holds its delegate weakly, so this reference keeps it alive.
    private val delegate = NotificationDelegate(deepLinks)

    init {
        center.delegate = delegate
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
            setSound(UNNotificationSound.defaultSound)
        }
        val request = UNNotificationRequest.requestWithIdentifier(
            identifier = NSUUID().UUIDString,
            content = content,
            trigger = null,
        )
        center.addNotificationRequest(request, null)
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
    ) : NSObject(), UNUserNotificationCenterDelegateProtocol {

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
            if (didReceiveNotificationResponse.actionIdentifier == UNNotificationDefaultActionIdentifier) {
                val conversationId = didReceiveNotificationResponse.notification.request.content.threadIdentifier
                if (conversationId.isNotEmpty()) deepLinks.open(conversationId)
            }
            withCompletionHandler()
        }
    }
}
