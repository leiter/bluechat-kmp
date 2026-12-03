package com.bluechat.presentation.components

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.unit.dp
import com.bluechat.ui.theme.BluechatTheme

/**
 * Three pulsing dots in an incoming bubble. Announced once, politely, as "<name> is typing",
 * because the animation itself means nothing to a screen reader.
 */
@Composable
fun TypingIndicator(senderName: String?, modifier: Modifier = Modifier) {
    val colors = BluechatTheme.colors
    val label = "${senderName?.takeIf { it.isNotBlank() } ?: "They"} is typing"
    val transition = rememberInfiniteTransition()
    val alphas = listOf(0, 150, 300).map { delay ->
        val alpha by transition.animateFloat(
            initialValue = 0.3f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(tween(500, delayMillis = delay), RepeatMode.Reverse),
        )
        alpha
    }

    Surface(
        color = colors.bubbleIncoming,
        shape = RoundedCornerShape(topStart = 4.dp, topEnd = 16.dp, bottomStart = 16.dp, bottomEnd = 16.dp),
        modifier = modifier.clearAndSetSemantics {
            contentDescription = label
            liveRegion = LiveRegionMode.Polite
        },
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            alphas.forEach { TypingDot(alpha = it, color = colors.onBubbleIncoming) }
        }
    }
}

@Composable
private fun TypingDot(alpha: Float, color: Color) {
    Box(Modifier.size(8.dp).alpha(alpha).background(color, CircleShape))
}
