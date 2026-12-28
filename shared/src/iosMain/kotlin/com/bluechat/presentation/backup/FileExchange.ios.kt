package com.bluechat.presentation.backup

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import com.bluechat.data.ble.bleLog
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.useContents
import kotlinx.cinterop.usePinned
import platform.CoreGraphics.CGRectMake
import platform.Foundation.NSData
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSURL
import platform.Foundation.URLByAppendingPathComponent
import platform.Foundation.create
import platform.Foundation.dataWithContentsOfURL
import platform.Foundation.writeToURL
import platform.UniformTypeIdentifiers.UTTypeData
import platform.UIKit.UIActivityTypeCopyToPasteboard
import platform.UIKit.UIActivityViewController
import platform.UIKit.UIApplication
import platform.UIKit.UIDocumentPickerViewController
import platform.UIKit.UIDocumentPickerDelegateProtocol
import platform.UIKit.UIViewController
import platform.UIKit.popoverPresentationController
import platform.darwin.NSObject

/**
 * The share sheet to send a file out, the document picker to take one in.
 *
 * Run on the iPhone and iPad simulators by `testExportAndRemoveIdentity`, not on a device.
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
                // A copy on the pasteboard is gone with the next thing copied, and what counts
                // as an export here lets the person delete the key it holds.
                sheet.excludedActivityTypes = listOf(UIActivityTypeCopyToPasteboard)
                // Only a finished share is an export. The sheet opening proves nothing, and
                // "Remove this identity from this phone" is offered on the strength of this.
                sheet.completionWithItemsHandler = { _, completed, _, error ->
                    if (error != null) bleLog("Backup", "sharing the export failed: ${error.localizedDescription}")
                    callback(completed && error == null)
                }
                // On an iPad the sheet is a popover, and UIKit throws if it has no anchor.
                // Compose has no UIView for the button, so it is centred, without an arrow.
                sheet.popoverPresentationController?.apply {
                    sourceView = presenter.view
                    sourceRect = presenter.view.bounds.useContents {
                        CGRectMake(size.width / 2, size.height / 2, 0.0, 0.0)
                    }
                    permittedArrowDirections = 0u
                }
                presenter.presentViewController(sheet, animated = true, completion = null)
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
