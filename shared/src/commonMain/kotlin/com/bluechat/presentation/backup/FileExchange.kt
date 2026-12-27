package com.bluechat.presentation.backup

import androidx.compose.runtime.Composable

/**
 * Handing a file to the platform, and taking one back (M5, design §6.3).
 *
 * `expect` at the Compose layer rather than an injected interface, against the usual rule,
 * because both sides need something a singleton cannot hold: Android an activity result
 * launcher registered with the composition, iOS the view controller to present from. The
 * logic stays in [BackupViewModel]; these only move bytes.
 */
interface FileSaver {
    /** Opens the platform's "save a file" flow. [suggestedName] is a suggestion, not a promise. */
    fun save(suggestedName: String, bytes: ByteArray)
}

interface FilePicker {
    /** Opens the platform's file chooser; the callback gets `null` if the person backs out. */
    fun pick()
}

/** [onSaved] is false when the person backed out, or the platform refused to write. */
@Composable
expect fun rememberFileSaver(onSaved: (Boolean) -> Unit): FileSaver

@Composable
expect fun rememberFilePicker(onPicked: (ByteArray?) -> Unit): FilePicker
