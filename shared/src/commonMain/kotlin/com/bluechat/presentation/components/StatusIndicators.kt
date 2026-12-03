package com.bluechat.presentation.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.bluechat.domain.model.ConnectionState
import com.bluechat.domain.presence.Presence
import com.bluechat.presentation.a11y.connectionStateLabel
import com.bluechat.presentation.a11y.signalStrengthLabel
import com.bluechat.presentation.a11y.unreadLabel
import com.bluechat.ui.theme.BluechatTheme
import com.bluechat.util.SignalStrength

/*
 * Status at a glance. Colour is never the only signal: each indicator either sits next to a
 * text saying the same thing, or carries a content description; and filled vs hollow shapes
 * keep "connected" and "nearby" apart for colour-blind users.
 */

/**
 * A dot plus words for a connection: "● Connected", "● Reconnecting…". The words are visible,
 * so the dot is decorative.
 */
@Composable
fun ConnectionStatus(state: ConnectionState, modifier: Modifier = Modifier) {
    val colors = BluechatTheme.colors
    val dot = when (state) {
        ConnectionState.Connected -> colors.statusOnline
        ConnectionState.Connecting,
        ConnectionState.Disconnecting,
        ConnectionState.Reconnecting -> colors.statusPending
        ConnectionState.Disconnected -> colors.statusOffline
    }
    StatusLabel(color = dot, text = connectionStateLabel(state), modifier = modifier)
}

/** A coloured dot followed by [text]; the text is what is read out. */
@Composable
fun StatusLabel(color: Color, text: String, modifier: Modifier = Modifier) {
    Row(modifier = modifier, verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(8.dp).background(color, CircleShape))
        Spacer(Modifier.width(6.dp))
        Text(
            text = text,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/**
 * B5: a filled dot for [Presence.Connected], a ring for [Presence.Nearby], nothing otherwise.
 *
 * "Not nearby" is the normal state for most contacts most of the time, so it gets no mark.
 * Only the reachable ones stand out.
 */
@Composable
fun PresenceIndicator(presence: Presence, modifier: Modifier = Modifier) {
    val label = presenceLabel(presence) ?: return
    val color = BluechatTheme.colors.statusOnline
    val shape = Modifier
        .size(10.dp)
        .semantics { contentDescription = label }
    when (presence) {
        Presence.Connected -> Box(modifier.then(shape).background(color, CircleShape))
        Presence.Nearby -> Box(modifier.then(shape).border(2.dp, color, CircleShape))
        Presence.NotNearby -> Unit
    }
}

/** Text for [presence], or `null` for [Presence.NotNearby], which callers describe themselves. */
fun presenceLabel(presence: Presence): String? = when (presence) {
    Presence.Connected -> "Connected"
    Presence.Nearby -> "Nearby"
    Presence.NotNearby -> null
}

/** Four bars, as on a phone's status bar. Spoken as "Signal good" etc. */
@Composable
fun SignalStrengthIndicator(signalStrength: SignalStrength, modifier: Modifier = Modifier) {
    val colors = BluechatTheme.colors
    // Bar count carries the meaning; colour only reinforces it.
    val active = when (signalStrength) {
        SignalStrength.Excellent, SignalStrength.Good -> colors.statusOnline
        SignalStrength.Fair -> colors.statusPending
        SignalStrength.Poor -> MaterialTheme.colorScheme.error
        SignalStrength.None -> colors.statusOffline
    }
    val inactive = MaterialTheme.colorScheme.outlineVariant
    val label = signalStrengthLabel(signalStrength)

    Row(
        modifier = modifier.clearAndSetSemantics { contentDescription = label },
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        verticalAlignment = Alignment.Bottom,
    ) {
        listOf(6, 10, 14, 18).forEachIndexed { index, height ->
            Box(
                modifier = Modifier
                    .width(4.dp)
                    .height(height.dp)
                    .clip(RoundedCornerShape(1.dp))
                    .background(if (index < signalStrength.bars) active else inactive),
            )
        }
    }
}

/** The unread count on a chat row, read out as "3 unread messages" rather than "3". */
@Composable
fun UnreadBadge(count: Int, muted: Boolean, modifier: Modifier = Modifier) {
    // A muted conversation still counts, but should not shout.
    val container = if (muted) MaterialTheme.colorScheme.surfaceContainerHighest else MaterialTheme.colorScheme.primary
    val content = if (muted) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onPrimary
    val label = unreadLabel(count)
    Surface(
        shape = CircleShape,
        color = container,
        contentColor = content,
        modifier = modifier.clearAndSetSemantics { contentDescription = label },
    ) {
        Text(
            text = if (count > 99) "99+" else count.toString(),
            style = MaterialTheme.typography.labelSmall,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
        )
    }
}
