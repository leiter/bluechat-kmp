package com.bluechat.domain.identity

import com.bluechat.domain.repository.BleController
import com.bluechat.domain.repository.BlePeripheralServer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** What happened to the stored identity. */
enum class IdentityChange { Imported, Removed }

/** [notice] is what to tell the person about it. */
data class IdentityReplaced(val change: IdentityChange, val notice: String)

/**
 * Whether this process may still act as the identity it started with (design §6.3, M5).
 *
 * The key is read once, at startup, so after an import or a removal the process goes on
 * signing as somebody this phone no longer is. Android ends the process; iOS cannot, and only
 * asking the person to close the app left Bluetooth up and every screen a "Back" away, so
 * messages could be filed under the old identity in the new one's database. So the radio goes
 * quiet, and once [replaced] is set the whole app shows nothing but the request to start over.
 *
 * Call from the main thread, like everything that starts or stops the server.
 */
class RunningIdentity(
    private val server: BlePeripheralServer,
    private val bleController: BleController,
) {
    private val _replaced = MutableStateFlow<IdentityReplaced?>(null)

    /** Never goes back to `null`: only a new process loads the new key. */
    val replaced: StateFlow<IdentityReplaced?> = _replaced.asStateFlow()

    /** Stops the server and drops the client's link, without a reconnect. */
    suspend fun goQuiet() {
        server.stopAdvertising()
        bleController.disconnect()
    }

    /** The stored key is no longer ours. Quiet again: a link may have come up meanwhile. */
    suspend fun markReplaced(change: IdentityChange, notice: String) {
        // First, so that the screens which could start a link are gone before it is dropped.
        _replaced.value = IdentityReplaced(change, notice)
        goQuiet()
    }
}
