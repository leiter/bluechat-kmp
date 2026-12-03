package com.bluechat.presentation.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Done
import androidx.compose.material.icons.filled.DoneAll
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.bluechat.domain.model.ChatMessage
import com.bluechat.domain.model.DeliveryStatus
import com.bluechat.presentation.a11y.deliveryStatusLabel
import com.bluechat.presentation.a11y.describeMessage
import com.bluechat.ui.theme.BluechatTheme
import com.bluechat.util.formatRelativeTime

/**
 * One message. Ours are old rose on the right, theirs vanilla on the left; text colours come
 * from the theme, so both stay readable in dark mode.
 *
 * A screen reader hears the bubble as one unit ("You, 10:42: Hello. Read."), built by
 * [describeMessage], instead of four fragments with a "✓✓" in between.
 */
@Composable
fun ChatBubble(
    message: ChatMessage,
    senderName: String?,
    maxWidth: Dp,
    modifier: Modifier = Modifier,
) {
    val colors = BluechatTheme.colors
    val outgoing = message.isFromLocalUser
    val time = if (message.timestamp > 0) formatRelativeTime(message.timestamp) else ""
    val description = describeMessage(message, senderName, time)

    Surface(
        color = if (outgoing) colors.bubbleOutgoing else colors.bubbleIncoming,
        contentColor = if (outgoing) colors.onBubbleOutgoing else colors.onBubbleIncoming,
        shape = RoundedCornerShape(
            topStart = if (outgoing) 16.dp else 4.dp,
            topEnd = if (outgoing) 4.dp else 16.dp,
            bottomStart = 16.dp,
            bottomEnd = 16.dp,
        ),
        modifier = modifier
            .widthIn(max = maxWidth)
            .clearAndSetSemantics { contentDescription = description },
    ) {
        Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
            Text(text = message.message, style = MaterialTheme.typography.bodyLarge)
            if (time.isNotEmpty() || outgoing) {
                Row(
                    modifier = Modifier.align(Alignment.End).padding(top = 2.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (time.isNotEmpty()) {
                        Text(text = time, style = MaterialTheme.typography.labelSmall)
                    }
                    if (outgoing) DeliveryStatusMark(message.deliveryStatus)
                }
            }
        }
    }
}

/**
 * Ticks for the usual states; words as well where the user may have to act on it
 * ("Queued", "Failed"). Read differs from Delivered by its colour *and* the word "Read", so
 * not by colour alone.
 */
@Composable
private fun DeliveryStatusMark(status: DeliveryStatus) {
    val icon = when (status) {
        DeliveryStatus.Queued, DeliveryStatus.Sending -> Icons.Outlined.Schedule
        DeliveryStatus.Sent -> Icons.Filled.Done
        DeliveryStatus.Delivered, DeliveryStatus.Read -> Icons.Filled.DoneAll
        DeliveryStatus.Failed -> Icons.Outlined.ErrorOutline
    }
    Icon(
        imageVector = icon,
        contentDescription = null, // The bubble's description says it.
        tint = if (status == DeliveryStatus.Read) BluechatTheme.colors.readReceipt else LocalContentColor.current,
        modifier = Modifier.size(14.dp),
    )
    if (status == DeliveryStatus.Queued || status == DeliveryStatus.Failed || status == DeliveryStatus.Read) {
        Text(text = deliveryStatusLabel(status), style = MaterialTheme.typography.labelSmall)
    }
}
