package com.bluechat.ui.theme

import androidx.compose.ui.graphics.Color

// The brand hues. Everything else in the theme is derived from these, so the app keeps its
// look; what changed is that every colour that carries text now has a partner checked for
// contrast (ThemeContrastTest), in light and in dark.
val OldRose = Color(0xFFCD8B76)
val Vanilla = Color(0xFFE1D89F)
val DarkSlateGrey = Color(0xFF27474E)
val Plum = Color(0xFF7D387D)

internal object LightTokens {
    val primary = DarkSlateGrey
    val onPrimary = Color(0xFFFFFFFF)
    val primaryContainer = Color(0xFFC4E6EC)
    val onPrimaryContainer = Color(0xFF0E2A30)
    val secondary = Plum
    val onSecondary = Color(0xFFFFFFFF)
    val secondaryContainer = Color(0xFFF7D8F2)
    val onSecondaryContainer = Color(0xFF33003A)
    val tertiary = Color(0xFF8A4B37) // Old rose, darkened until white text reads on it.
    val onTertiary = Color(0xFFFFFFFF)
    val tertiaryContainer = Color(0xFFFFDBCF)
    val onTertiaryContainer = Color(0xFF3A0B00)
    val background = Color(0xFFFBFAF7)
    val onBackground = Color(0xFF1B1C1C)
    val surface = Color(0xFFFBFAF7)
    val onSurface = Color(0xFF1B1C1C)
    val surfaceVariant = Color(0xFFDCE4E6)
    val onSurfaceVariant = Color(0xFF40484A)
    val surfaceContainerLowest = Color(0xFFFFFFFF)
    val surfaceContainerLow = Color(0xFFF5F4F1)
    val surfaceContainer = Color(0xFFEFEEEB)
    val surfaceContainerHigh = Color(0xFFE9E8E5)
    val surfaceContainerHighest = Color(0xFFE3E2DF)
    val outline = Color(0xFF70797B)
    val outlineVariant = Color(0xFFC0C8CA)
    val error = Color(0xFFB3261E)
    val onError = Color(0xFFFFFFFF)
    val errorContainer = Color(0xFFF9DEDC)
    val onErrorContainer = Color(0xFF410E0B)
    val inverseSurface = Color(0xFF303131)
    val inverseOnSurface = Color(0xFFF2F1EE)
    val inversePrimary = Color(0xFF8FCFDB)
}

internal object DarkTokens {
    // Old rose, a shade lighter: the brand tone itself reaches only 4.3:1 as text on the
    // darkest surfaces (dialogs, the composer field).
    val primary = Color(0xFFD89B86)
    val onPrimary = Color(0xFF1F0700)
    val primaryContainer = DarkSlateGrey
    val onPrimaryContainer = Vanilla
    val secondary = Color(0xFFE8B3E6)
    val onSecondary = Color(0xFF4A0D4C)
    val secondaryContainer = Plum
    val onSecondaryContainer = Color(0xFFFFE3F9)
    val tertiary = Vanilla
    val onTertiary = Color(0xFF353100)
    val tertiaryContainer = Color(0xFF4E4A1F)
    val onTertiaryContainer = Color(0xFFF3ECC0)
    val background = Color(0xFF121615)
    val onBackground = Color(0xFFE1E3E3)
    val surface = Color(0xFF121615)
    val onSurface = Color(0xFFE1E3E3)
    val surfaceVariant = Color(0xFF3F4849)
    val onSurfaceVariant = Color(0xFFBFC8CA)
    val surfaceContainerLowest = Color(0xFF0D1110)
    val surfaceContainerLow = Color(0xFF1A1E1D)
    val surfaceContainer = Color(0xFF1E2221)
    val surfaceContainerHigh = Color(0xFF282D2C)
    val surfaceContainerHighest = Color(0xFF333837)
    val outline = Color(0xFF899294)
    val outlineVariant = Color(0xFF3F4849)
    val error = Color(0xFFFFB4AB)
    val onError = Color(0xFF690005)
    val errorContainer = Color(0xFF93000A)
    val onErrorContainer = Color(0xFFFFDAD6)
    val inverseSurface = Color(0xFFE1E3E3)
    val inverseOnSurface = Color(0xFF2E3131)
    val inversePrimary = DarkSlateGrey
}
