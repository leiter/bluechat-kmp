package com.bluechat

import androidx.compose.ui.uikit.OnFocusBehavior
import androidx.compose.ui.window.ComposeUIViewController

/**
 * `DoNothing`: the chat makes room for the keyboard itself (`imePadding`). With iOS Compose's
 * default, `FocusableAboveKeyboard`, the whole window was pushed up as well, which moved the
 * top bars half off screen while typing, so "Back" could not be tapped (seen on the iPad,
 * where both panes moved).
 */
fun MainViewController() = ComposeUIViewController(
    configure = { onFocusBehavior = OnFocusBehavior.DoNothing },
) { App() }
