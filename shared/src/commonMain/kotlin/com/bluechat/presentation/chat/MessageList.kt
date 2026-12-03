package com.bluechat.presentation.chat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import com.bluechat.domain.model.ChatMessage
import com.bluechat.presentation.components.ChatBubble
import com.bluechat.presentation.components.DateSeparator
import com.bluechat.presentation.components.TypingIndicator
import com.bluechat.util.isSameDay

/**
 * The history, newest at the bottom, with a date between days and the typing dots last.
 * Follows new messages as they arrive.
 *
 * Bubbles take at most 80 % of the width, and never more than [MAX_BUBBLE_WIDTH]: on an iPad
 * or a tablet in landscape a full-width line of text is hard to read.
 */
@Composable
fun MessageList(
    messages: List<ChatMessage>,
    peerName: String?,
    isRemoteTyping: Boolean,
    modifier: Modifier = Modifier,
) {
    val listState = rememberLazyListState()
    LaunchedEffect(messages.size, isRemoteTyping) {
        val last = messages.size + (if (isRemoteTyping) 1 else 0) - 1
        if (last >= 0) listState.animateScrollToItem(last)
    }

    BoxWithConstraints(modifier = modifier.fillMaxWidth()) {
        val bubbleWidth: Dp = min(maxWidth * 0.8f, MAX_BUBBLE_WIDTH)
        LazyColumn(
            state = listState,
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            itemsIndexed(messages) { index, message ->
                Column(Modifier.fillMaxWidth()) {
                    val newDay = index == 0 || !isSameDay(messages[index - 1].timestamp, message.timestamp)
                    if (newDay && message.timestamp > 0) DateSeparator(epochMillis = message.timestamp)
                    Box(
                        modifier = Modifier.fillMaxWidth(),
                        contentAlignment = if (message.isFromLocalUser) Alignment.CenterEnd else Alignment.CenterStart,
                    ) {
                        ChatBubble(message = message, senderName = peerName, maxWidth = bubbleWidth)
                    }
                }
            }
            if (isRemoteTyping) {
                item { TypingIndicator(senderName = peerName) }
            }
        }
    }
}

private val MAX_BUBBLE_WIDTH = 520.dp
