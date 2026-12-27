package com.bluechat.presentation.backup

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import com.bluechat.data.ble.bleLog
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.usePinned
import platform.Foundation.NSData
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSURL
import platform.Foundation.URLByAppendingPathComponent
import platform.Foundation.create
import platform.Foundation.dataWithContentsOfURL
import platform.Foundation.writeToURL
import platform.UniformTypeIdentifiers.UTTypeData
import platform.UIKit.UIActivityViewController
import platform.UIKit.UIApplication
import platform.UIKit.UIDocumentPickerViewController
import platform.UIKit.UIDocumentPickerDelegateProtocol
import platform.UIKit.UIViewController
import platform.darwin.NSObject

/**
 * The share sheet to send a file out, the document picker to take one in.
 *
 * **Not device-verified** -- there is no Mac on the development machine, so this compiles and
 * has never run. The Android half is the one that has been exercised (M5).
 */
@OptIn(ExperimentalForeignApi::class)
@Composable
actual fun rememberFileSaver(onSaved: (Boolean) -> Unit): FileSaver {
    val callback by rememberUpdatedState(onSaved)
    return remember {
        object : FileSaver {
            override fun save(suggestedName: String, bytes: ByteArray) {
                val root = NSURL.fileURLWithPath(NSTemporaryDirectory())
                val url = root.URLByAppendingPathComponent(suggestedName)
                if (url == null || !bytes.toNSData().writeToURL(url, atomically = true)) {
                    bleLog("Backup", "could not stage the export for the share sheet")
                    callback(false)
                    return
                }
                val sheet = UIActivityViewController(listOf(url), null)
                val presenter = topViewController()
                if (presenter == null) {
                    callback(false)
                    return
                }
                presenter.presentViewController(sheet, animated = true, completion = null)
                // The share sheet does not say what the person did with the file, and
                // guessing would either lose the reminder about the passphrase or claim an
                // export that never happened. Offering it counts as done.
                callback(true)
            }
        }
    }
}

@OptIn(ExperimentalForeignApi::class)
@Composable
actual fun rememberFilePicker(onPicked: (ByteArray?) -> Unit): FilePicker {
    val callback by rememberUpdatedState(onPicked)
    // Held across the presentation: UIKit keeps only a weak reference to a delegate.
    val delegate = remember { mutableListOf<NSObject>() }
    return remember {
        object : FilePicker {
            override fun pick() {
                val presenter = topViewController()
                if (presenter == null) {
                    callback(null)
                    return
                }
                val picker = UIDocumentPickerViewController(forOpeningContentTypes = listOf(UTTypeData))
                val handler = object : NSObject(), UIDocumentPickerDelegateProtocol {
                    override fun documentPicker(
                        controller: UIDocumentPickerViewController,
                        didPickDocumentsAtURLs: List<*>,
                    ) {
                        val url = didPickDocumentsAtURLs.firstOrNull() as? NSURL
                        // A file outside the app's container needs this, and it is balanced
                        // the moment the bytes are read.
                        val opened = url?.startAccessingSecurityScopedResource() ?: false
                        val data = url?.let { NSData.dataWithContentsOfURL(it) }
                        if (opened) url.stopAccessingSecurityScopedResource()
                        delegate.clear()
                        callback(data?.toByteArray())
                    }

                    override fun documentPickerWasCancelled(controller: UIDocumentPickerViewController) {
                        delegate.clear()
                        callback(null)
                    }
                }
                delegate += handler
                picker.delegate = handler
                presenter.presentViewController(picker, animated = true, completion = null)
            }
        }
    }
}

private fun topViewController(): UIViewController? {
    var controller = UIApplication.sharedApplication.keyWindow?.rootViewController
    while (controller?.presentedViewController != null) controller = controller.presentedViewController
    return controller
}

@OptIn(ExperimentalForeignApi::class)
private fun ByteArray.toNSData(): NSData = usePinned { pinned ->
    NSData.create(bytes = pinned.addressOf(0), length = size.toULong())
}

@OptIn(ExperimentalForeignApi::class)
private fun NSData.toByteArray(): ByteArray = ByteArray(length.toInt()).apply {
    if (isNotEmpty()) usePinned { pinned -> platform.posix.memcpy(pinned.addressOf(0), bytes, length) }
}
