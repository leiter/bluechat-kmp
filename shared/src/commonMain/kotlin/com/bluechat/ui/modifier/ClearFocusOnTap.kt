package com.bluechat.ui.modifier

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusTarget
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController

/**
 * Takes focus off the text field and puts the keyboard away when the person taps the page
 * rather than something on it: the message list, a top bar's title, empty space.
 *
 * iOS has no system back button or gesture that dismisses the keyboard, so without this
 * the only way out of a field is to leave the screen. `App` puts it once on the root, which
 * covers every screen and both panes. Dialogs are windows of their own and are not covered;
 * tapping outside one closes it anyway.
 *
 * **Passes.** The down is seen on the Initial pass, before a list or scrolling column can
 * hide it, and the decision is made on the Final pass, after every child has had its say.
 * If any child consumed the gesture — a button (Send keeps the keyboard up, as in any chat
 * app), a row, the text field placing its caret, a scroll — it was a tap on *something*
 * and focus stays put. Nothing is consumed here, so this never takes a gesture from a child.
 * (`detectTapGestures` on the Main pass never fires on a root above lists.)
 *
 * **Focus is moved, not cleared.** Ported from newverse, where on some Android devices an
 * empty `clearFocus` was undone 16 ms later: the window regained focus, Compose restored the
 * field and the keyboard came back. Handing focus to a sink on this node leaves nothing to
 * restore. The sink is a bare [focusTarget]: no semantics, so no extra screen-reader stop.
 */
@Composable
fun Modifier.clearFocusOnTap(): Modifier {
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val sink = remember { FocusRequester() }
    return this
        .focusRequester(sink)
        .focusTarget()
        .pointerInput(Unit) {
            awaitEachGesture {
                awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                var claimedByAChild = false
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Final)
                    if (event.changes.any { it.isConsumed }) claimedByAChild = true
                    if (event.changes.all { !it.pressed }) break
                }
                if (!claimedByAChild) {
                    // The sink is on this node, so it is attached whenever this runs;
                    // clearing is the fallback should that ever stop being true.
                    runCatching { sink.requestFocus() }
                        .onFailure { focusManager.clearFocus(force = true) }
                    keyboard?.hide()
                }
            }
        }
}
