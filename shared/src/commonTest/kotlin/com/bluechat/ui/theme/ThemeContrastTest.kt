package com.bluechat.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import kotlin.math.max
import kotlin.math.min
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * WCAG 2.1 contrast for every pair the app draws text or status graphics with, in light and
 * dark: 4.5:1 for text (AA, normal size), 3:1 for graphics that carry meaning (1.4.11).
 *
 * Change a colour in Colors.kt or Theme.kt and this says whether it is still readable.
 */
class ThemeContrastTest {

    @Test
    fun lightTheme() = assertReadable(LightColorScheme, LightBluechatColors, "light")

    @Test
    fun darkTheme() = assertReadable(DarkColorScheme, DarkBluechatColors, "dark")

    private fun assertReadable(scheme: ColorScheme, app: BluechatColors, name: String) {
        val failures = buildList {
            fun text(label: String, fg: Color, bg: Color) = check(label, fg, bg, TEXT)?.let(::add)
            fun graphic(label: String, fg: Color, bg: Color) = check(label, fg, bg, GRAPHIC)?.let(::add)

            with(scheme) {
                text("onPrimary/primary", onPrimary, primary)
                text("onPrimaryContainer/primaryContainer", onPrimaryContainer, primaryContainer)
                text("onSecondary/secondary", onSecondary, secondary)
                text("onSecondaryContainer/secondaryContainer", onSecondaryContainer, secondaryContainer)
                text("onTertiary/tertiary", onTertiary, tertiary)
                text("onTertiaryContainer/tertiaryContainer", onTertiaryContainer, tertiaryContainer)
                text("onError/error", onError, error)
                text("onErrorContainer/errorContainer", onErrorContainer, errorContainer)
                text("onBackground/background", onBackground, background)
                for ((surfaceName, surface) in surfaces()) {
                    text("onSurface/$surfaceName", onSurface, surface)
                    text("onSurfaceVariant/$surfaceName", onSurfaceVariant, surface)
                    text("primary/$surfaceName (text buttons)", primary, surface)
                    text("error/$surfaceName (error text)", error, surface)
                }
                text("inverseOnSurface/inverseSurface", inverseOnSurface, inverseSurface)
                graphic("outline/surface", outline, surface)
            }
            with(app) {
                text("onBubbleOutgoing/bubbleOutgoing", onBubbleOutgoing, bubbleOutgoing)
                text("onBubbleIncoming/bubbleIncoming", onBubbleIncoming, bubbleIncoming)
                text("onWarningContainer/warningContainer", onWarningContainer, warningContainer)
                graphic("readReceipt/bubbleOutgoing", readReceipt, bubbleOutgoing)
                for ((surfaceName, surface) in scheme.surfaces()) {
                    graphic("statusOnline/$surfaceName", statusOnline, surface)
                    graphic("statusPending/$surfaceName", statusPending, surface)
                    graphic("statusOffline/$surfaceName", statusOffline, surface)
                    graphic("favourite/$surfaceName", favourite, surface)
                }
            }
        }
        assertTrue(failures.isEmpty(), "$name theme below WCAG contrast:\n" + failures.joinToString("\n"))
    }

    /** Every surface text is drawn on: screens, lists, cards, the composer, dialogs. */
    private fun ColorScheme.surfaces() = listOf(
        "surface" to surface,
        "surfaceContainer" to surfaceContainer,
        "surfaceContainerHigh" to surfaceContainerHigh,
        "surfaceContainerHighest" to surfaceContainerHighest,
    )

    private fun check(label: String, fg: Color, bg: Color, minimum: Double): String? {
        val ratio = contrast(fg, bg)
        return if (ratio < minimum) "  $label: ${(ratio * 100).toInt() / 100.0} < $minimum" else null
    }

    private fun contrast(a: Color, b: Color): Double {
        val la = a.luminance().toDouble()
        val lb = b.luminance().toDouble()
        return (max(la, lb) + 0.05) / (min(la, lb) + 0.05)
    }

    private companion object {
        const val TEXT = 4.5
        const val GRAPHIC = 3.0
    }
}
