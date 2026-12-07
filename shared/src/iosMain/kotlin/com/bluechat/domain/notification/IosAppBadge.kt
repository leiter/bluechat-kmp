package com.bluechat.domain.notification

import com.bluechat.data.ble.bleLog
import com.bluechat.domain.repository.ConversationRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import platform.UserNotifications.UNUserNotificationCenter

/**
 * The app icon's badge: every unread message, across all conversations, the same count the
 * chat list shows. It follows the database, so it goes up when the coordinator stores a
 * message (also while the app runs in the background for Bluetooth) and down when a chat
 * marks its messages read.
 *
 * Permission is the notification permission, which [IosMessageNotifier] already asks for with
 * the badge option. Android has nothing to do here: launchers show a dot for the notification.
 */
class IosAppBadge(
    private val conversations: ConversationRepository,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    /** Once per process, from `initKoin`. */
    fun start() {
        scope.launch {
            conversations.observeTotalUnread().distinctUntilChanged().collect { count ->
                // iOS 16+, the deployment target. The old `applicationIconBadgeNumber` is deprecated.
                UNUserNotificationCenter.currentNotificationCenter().setBadgeCount(count.toLong()) { error ->
                    if (error != null) bleLog("Badge", "could not set the badge: ${error.localizedDescription}")
                }
            }
        }
    }
}
