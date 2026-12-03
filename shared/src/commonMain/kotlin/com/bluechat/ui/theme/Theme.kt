package com.bluechat.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

internal val LightColorScheme: ColorScheme = with(LightTokens) {
    lightColorScheme(
        primary = primary, onPrimary = onPrimary,
        primaryContainer = primaryContainer, onPrimaryContainer = onPrimaryContainer,
        secondary = secondary, onSecondary = onSecondary,
        secondaryContainer = secondaryContainer, onSecondaryContainer = onSecondaryContainer,
        tertiary = tertiary, onTertiary = onTertiary,
        tertiaryContainer = tertiaryContainer, onTertiaryContainer = onTertiaryContainer,
        background = background, onBackground = onBackground,
        surface = surface, onSurface = onSurface,
        surfaceVariant = surfaceVariant, onSurfaceVariant = onSurfaceVariant,
        surfaceContainerLowest = surfaceContainerLowest, surfaceContainerLow = surfaceContainerLow,
        surfaceContainer = surfaceContainer, surfaceContainerHigh = surfaceContainerHigh,
        surfaceContainerHighest = surfaceContainerHighest,
        surfaceBright = surface, surfaceDim = surfaceContainerHighest,
        outline = outline, outlineVariant = outlineVariant,
        error = error, onError = onError,
        errorContainer = errorContainer, onErrorContainer = onErrorContainer,
        inverseSurface = inverseSurface, inverseOnSurface = inverseOnSurface,
        inversePrimary = inversePrimary,
    )
}

internal val DarkColorScheme: ColorScheme = with(DarkTokens) {
    darkColorScheme(
        primary = primary, onPrimary = onPrimary,
        primaryContainer = primaryContainer, onPrimaryContainer = onPrimaryContainer,
        secondary = secondary, onSecondary = onSecondary,
        secondaryContainer = secondaryContainer, onSecondaryContainer = onSecondaryContainer,
        tertiary = tertiary, onTertiary = onTertiary,
        tertiaryContainer = tertiaryContainer, onTertiaryContainer = onTertiaryContainer,
        background = background, onBackground = onBackground,
        surface = surface, onSurface = onSurface,
        surfaceVariant = surfaceVariant, onSurfaceVariant = onSurfaceVariant,
        surfaceContainerLowest = surfaceContainerLowest, surfaceContainerLow = surfaceContainerLow,
        surfaceContainer = surfaceContainer, surfaceContainerHigh = surfaceContainerHigh,
        surfaceContainerHighest = surfaceContainerHighest,
        surfaceBright = surfaceContainerHighest, surfaceDim = surface,
        outline = outline, outlineVariant = outlineVariant,
        error = error, onError = onError,
        errorContainer = errorContainer, onErrorContainer = onErrorContainer,
        inverseSurface = inverseSurface, inverseOnSurface = inverseOnSurface,
        inversePrimary = inversePrimary,
    )
}

/**
 * The colours Material 3 has no role for: chat bubbles, connection states, the favourite star
 * and the warning banner.
 *
 * Each `onX` is the text colour for `X` and is checked for 4.5:1 contrast. The status colours,
 * [favourite] and [readReceipt] are graphics drawn on [ColorScheme.surface] (or, for
 * [readReceipt], on [bubbleOutgoing]) and are checked for 3:1. None of them is ever the only
 * signal: every status also has a text or a content description.
 */
@Immutable
data class BluechatColors(
    val bubbleOutgoing: Color,
    val onBubbleOutgoing: Color,
    val bubbleIncoming: Color,
    val onBubbleIncoming: Color,
    val readReceipt: Color,
    val statusOnline: Color,
    val statusPending: Color,
    val statusOffline: Color,
    val favourite: Color,
    val warningContainer: Color,
    val onWarningContainer: Color,
)

internal val LightBluechatColors = BluechatColors(
    bubbleOutgoing = OldRose,
    onBubbleOutgoing = Color(0xFF1B1C1C),
    bubbleIncoming = Vanilla,
    onBubbleIncoming = Color(0xFF1B1C1C),
    readReceipt = Color(0xFF08385F),
    statusOnline = Color(0xFF2E7D32),
    statusPending = Color(0xFF8A5A00),
    statusOffline = LightTokens.outline,
    favourite = Color(0xFF8C6D00),
    warningContainer = Color(0xFFFFE9B0),
    onWarningContainer = Color(0xFF3D2E00),
)

internal val DarkBluechatColors = BluechatColors(
    bubbleOutgoing = Color(0xFF5E3427),
    onBubbleOutgoing = Color(0xFFFFE3DA),
    bubbleIncoming = Color(0xFF3C3A22),
    onBubbleIncoming = Color(0xFFF0E9C2),
    readReceipt = Color(0xFF9CCAFF),
    statusOnline = Color(0xFF81C784),
    statusPending = Color(0xFFFFC857),
    statusOffline = DarkTokens.outline,
    favourite = Color(0xFFFFD54F),
    warningContainer = Color(0xFF4A3A00),
    onWarningContainer = Color(0xFFFFE9B0),
)

private val LocalBluechatColors = staticCompositionLocalOf { LightBluechatColors }

@Composable
fun BluechatTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    CompositionLocalProvider(
        LocalBluechatColors provides if (darkTheme) DarkBluechatColors else LightBluechatColors,
    ) {
        MaterialTheme(
            colorScheme = if (darkTheme) DarkColorScheme else LightColorScheme,
            content = content,
        )
    }
}

/** `BluechatTheme.colors.bubbleOutgoing`, next to `MaterialTheme.colorScheme`. */
object BluechatTheme {
    val colors: BluechatColors
        @Composable @ReadOnlyComposable get() = LocalBluechatColors.current
}
