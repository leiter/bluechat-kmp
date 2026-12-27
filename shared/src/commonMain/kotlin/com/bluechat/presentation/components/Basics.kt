package com.bluechat.presentation.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.StarOutline
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.bluechat.ui.theme.BluechatTheme

/*
 * The small building blocks every screen uses, so that a "Back" button, an error or an empty
 * list looks, reads and is announced the same everywhere.
 */

/**
 * The top bar's way out. An arrow with a spoken [label] ("Back" unless leaving does something
 * more, such as disconnecting, in which case use a text button that says so).
 */
@Composable
fun BackButton(onClick: () -> Unit, label: String = "Back") {
    IconButton(onClick = onClick) {
        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = label)
    }
}

/** A section title. Marked as a heading, so screen-reader users can jump between sections. */
@Composable
fun SectionHeader(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = modifier
            .padding(horizontal = 16.dp)
            .padding(top = 16.dp, bottom = 8.dp)
            .semantics { heading() },
    )
}

enum class BannerTone {
    Error,
    Warning,

    /**
     * Something that went right, or a standing note. Material's own secondary container, not a
     * new colour pair of ours: the theme already guarantees its contrast, so this needs no
     * entry in `ThemeContrastTest`.
     */
    Info,
}

/**
 * A strip under the top bar for something the user should know right now: an error, or a
 * connection being retried. It is a polite live region, so a screen reader announces it when
 * it appears without the user having to find it.
 *
 * [onDismiss] adds a "Dismiss" button; [busy] a small spinner for things still in progress.
 */
@Composable
fun StatusBanner(
    message: String,
    tone: BannerTone,
    modifier: Modifier = Modifier,
    busy: Boolean = false,
    onDismiss: (() -> Unit)? = null,
) {
    val (container, content) = when (tone) {
        BannerTone.Error ->
            MaterialTheme.colorScheme.errorContainer to MaterialTheme.colorScheme.onErrorContainer
        BannerTone.Warning ->
            BluechatTheme.colors.warningContainer to BluechatTheme.colors.onWarningContainer
        BannerTone.Info ->
            MaterialTheme.colorScheme.secondaryContainer to MaterialTheme.colorScheme.onSecondaryContainer
    }
    Surface(color = container, contentColor = content, modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .padding(start = 16.dp, end = if (onDismiss != null) 4.dp else 16.dp)
                .padding(vertical = if (onDismiss != null) 2.dp else 12.dp)
                .semantics { liveRegion = LiveRegionMode.Polite },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (busy) {
                CircularProgressIndicator(
                    modifier = Modifier.size(16.dp),
                    strokeWidth = 2.dp,
                    color = content,
                )
                Spacer(Modifier.width(12.dp))
            }
            Text(message, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            if (onDismiss != null) {
                TextButton(onClick = onDismiss) { Text("Dismiss", color = content) }
            }
        }
    }
}

/** What an empty list says instead: what is missing, why, and (optionally) what to do. */
@Composable
fun EmptyState(
    icon: ImageVector,
    title: String,
    body: String,
    modifier: Modifier = Modifier,
    action: (@Composable () -> Unit)? = null,
) {
    Column(
        modifier = modifier.fillMaxSize().padding(32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        // Decorative: the title says the same thing.
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(48.dp),
        )
        Spacer(Modifier.height(16.dp))
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            textAlign = TextAlign.Center,
            modifier = Modifier.semantics { heading() },
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = body,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.widthIn(max = 360.dp),
        )
        if (action != null) {
            Spacer(Modifier.height(16.dp))
            action()
        }
    }
}

/**
 * A star that toggles a favourite. Announced as "Favourite" with its state ("on"/"off" from
 * the toggle, plus [name] so a list of stars is not a list of identical buttons).
 */
@Composable
fun FavouriteButton(isFavourite: Boolean, onToggle: () -> Unit, name: String) {
    IconToggleButton(
        checked = isFavourite,
        onCheckedChange = { onToggle() },
        modifier = Modifier.semantics {
            stateDescription = if (isFavourite) "Favourite" else "Not a favourite"
        },
    ) {
        Icon(
            imageVector = if (isFavourite) Icons.Filled.Star else Icons.Outlined.StarOutline,
            contentDescription = "Favourite $name",
            tint = if (isFavourite) BluechatTheme.colors.favourite else MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
