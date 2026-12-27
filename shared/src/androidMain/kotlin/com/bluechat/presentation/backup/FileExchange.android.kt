package com.bluechat.presentation.backup

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import androidx.compose.runtime.getValue
import com.bluechat.data.ble.bleLog

/**
 * The Storage Access Framework: the person picks the place, and the app never asks for a
 * storage permission or learns where the file went.
 *
 * The bytes are held until the chooser comes back, because the contract hands over a `Uri`
 * and not a stream to write into.
 */
@Composable
actual fun rememberFileSaver(onSaved: (Boolean) -> Unit): FileSaver {
    val context = LocalContext.current
    val callback by rememberUpdatedState(onSaved)
    val pending = remember { arrayOfNulls<ByteArray>(1) }
    val launcher = rememberLauncherForActivityResult(
        // Our own extension, so the chooser offers the right name; the MIME type is generic
        // because nothing else on the phone knows what a .bluechat file is.
        ActivityResultContracts.CreateDocument("application/octet-stream"),
    ) { uri: Uri? ->
        val bytes = pending[0]
        pending[0] = null
        if (uri == null || bytes == null) {
            callback(false)
            return@rememberLauncherForActivityResult
        }
        val written = runCatching {
            context.contentResolver.openOutputStream(uri)?.use { it.write(bytes) } ?: error("no stream")
        }
        written.exceptionOrNull()?.let { bleLog("Backup", "could not write the export: ${it.message}") }
        callback(written.isSuccess)
    }
    return remember(launcher) {
        object : FileSaver {
            override fun save(suggestedName: String, bytes: ByteArray) {
                pending[0] = bytes
                launcher.launch(suggestedName)
            }
        }
    }
}

@Composable
actual fun rememberFilePicker(onPicked: (ByteArray?) -> Unit): FilePicker {
    val context = LocalContext.current
    val callback by rememberUpdatedState(onPicked)
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri == null) {
            callback(null)
            return@rememberLauncherForActivityResult
        }
        val bytes = runCatching {
            context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
        }.getOrNull()
        if (bytes == null) bleLog("Backup", "could not read the chosen file")
        callback(bytes)
    }
    return remember(launcher) {
        object : FilePicker {
            // Any type: a file manager that does not know our extension would otherwise grey
            // the export out, and the person could not pick the file they just made.
            override fun pick() = launcher.launch(arrayOf("*/*"))
        }
    }
}
