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
import com.bluechat.domain.interaction.Choice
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
    items: List<ChatItem>,
    peerName: String?,
    isRemoteTyping: Boolean,
    modifier: Modifier = Modifier,
    /** M6: answers a vote shown here. Null where nothing can be answered (the server's chats). */
    onAnswer: ((interactionId: String, choice: Choice) -> Unit)? = null,
    /** M6: closes a vote of ours. Offered only on a vote this phone started. */
    onCloseVote: ((interactionId: String) -> Unit)? = null,
    /** Who we are, so a card can show which way we voted. */
    localPeerId: String? = null,
) {
    val listState = rememberLazyListState()
    LaunchedEffect(items.size, isRemoteTyping) {
        val last = items.size + (if (isRemoteTyping) 1 else 0) - 1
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
            itemsIndexed(items) { index, item ->
                Column(Modifier.fillMaxWidth()) {
                    val newDay = index == 0 || !isSameDay(items[index - 1].at, item.at)
                    if (newDay && item.at > 0) DateSeparator(epochMillis = item.at)
                    when (item) {
                        is ChatItem.Message -> Box(
                            modifier = Modifier.fillMaxWidth(),
                            contentAlignment =
                                if (item.message.isFromLocalUser) Alignment.CenterEnd else Alignment.CenterStart,
                        ) {
                            ChatBubble(message = item.message, senderName = peerName, maxWidth = bubbleWidth)
                        }

                        // Full width, unlike a bubble: a card is the conversation stopping to
                        // ask something, not one side saying it.
                        is ChatItem.Vote -> VoteCard(
                            state = item.state,
                            localPeerId = localPeerId,
                            onAnswer = onAnswer?.let { answer -> { choice -> answer(item.state.interactionId, choice) } },
                            onClose = onCloseVote?.let { close -> { close(item.state.interactionId) } },
                        )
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
