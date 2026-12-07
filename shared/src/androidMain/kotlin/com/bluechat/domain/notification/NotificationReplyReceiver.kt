package com.bluechat.domain.notification

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.RemoteInput
import com.bluechat.data.ble.bleLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject

/**
 * The Reply action of a message notification (E4). Declared in the app's manifest, not
 * exported: only our own `PendingIntent` reaches it.
 *
 * Sending can take longer than a receiver may run (the handshake and a write each have a 5 s
 * deadline), so the send runs in a process-wide scope and the receiver lets go after
 * [RECEIVER_BUDGET_MILLIS] at most. The process is normally held by `BluechatService`; if it is
 * not, the message is stored before anything goes on the air, so it is never lost silently.
 */
class NotificationReplyReceiver : BroadcastReceiver(), KoinComponent {
    private val replies: NotificationReplies by inject()

    override fun onReceive(context: Context, intent: Intent) {
        val conversationId = intent.getStringExtra(AndroidMessageNotifier.EXTRA_CONVERSATION_ID) ?: return
        val text = RemoteInput.getResultsFromIntent(intent)
            ?.getCharSequence(AndroidMessageNotifier.KEY_REPLY_TEXT)
            ?.toString()
            ?: return
        val pending = goAsync()
        val send = scope.launch {
            runCatching { replies.reply(conversationId, text) }
                .onFailure { bleLog("Notification", "reply failed: ${it.message}") }
        }
        scope.launch {
            withTimeoutOrNull(RECEIVER_BUDGET_MILLIS) { send.join() }
            pending.finish()
        }
    }

    private companion object {
        /** Under the 10 s a receiver may hold a `goAsync()` result. */
        const val RECEIVER_BUDGET_MILLIS = 9_000L
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    }
}
