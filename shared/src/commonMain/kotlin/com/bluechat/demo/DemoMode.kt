package com.bluechat.demo

import com.bluechat.data.ble.FixedBluetoothRadio
import com.bluechat.data.ble.simulated.SimulatedAir
import com.bluechat.data.ble.simulated.SimulatedCentral
import com.bluechat.data.ble.simulated.SimulatedPeripheralServer
import com.bluechat.domain.repository.BleController
import com.bluechat.domain.repository.BluetoothRadio
import com.bluechat.domain.repository.BlePeripheralServer
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.koin.core.module.Module
import org.koin.dsl.module

/*
 * Demo mode: the app runs on a simulated Bluetooth link with a scripted contact, so it can be
 * used in the iOS simulator and the Android emulator, which have no Bluetooth.
 *
 * Only the two Bluetooth objects are replaced. The database, the coordinator, notifications
 * and every screen are the real ones, which is the point: notifications, notification taps,
 * read receipts and layouts can be clicked through on a simulator.
 *
 * Debug builds only. The code is compiled into release builds too (Kotlin/Native has no
 * per-configuration source sets), but [DemoModeSettings.isAvailable] is false there, so it
 * can never be switched on.
 */

/** The persisted demo-mode switch. One instance per process, created before Koin starts. */
interface DemoModeSettings {
    /** True only in debug builds. */
    val isAvailable: Boolean

    /** The stored choice. Takes effect at the next app start. */
    val isEnabled: Boolean

    fun setEnabled(enabled: Boolean)

    /** Whether this process is running in demo mode (fixed at start). */
    val isActive: Boolean
}

/** Transport ids on the simulated air. */
internal object DemoAddresses {
    const val THIS_DEVICE = "DEMO-THIS-DEVICE"
    const val CONTACT = "DEMO-CONTACT"
}

/**
 * Replaces the Bluetooth bindings with the simulated link and starts the demo contact. Load it
 * after the platform and shared modules, so its definitions override theirs.
 */
fun demoModule(): Module = module {
    // Everything demo runs on the main thread: it is light, and the simulated link and the
    // server core then share one confined thread, as on iOS.
    val scope = CoroutineScope(
        SupervisorJob() + Dispatchers.Main +
            CoroutineExceptionHandler { _, e -> println("Bluechat demo mode: ${e.message}") },
    )

    single {
        SimulatedAir(
            // A typical negotiated MTU, so the app behaves as on a phone. "long" messages to the
            // demo contact still span several frames.
            frameSize = 185,
            // Keeps the demo contact "nearby" for presence while something holds the scan.
            scanRefreshMillis = 2_000,
        )
    }
    // The simulated link has no radio to switch off; the real one must not leak its state in.
    single<BluetoothRadio> { FixedBluetoothRadio() }
    single<BleController> { SimulatedCentral(get(), DemoAddresses.THIS_DEVICE, get(), get(), scope) }
    single<BlePeripheralServer> {
        SimulatedPeripheralServer(
            air = get(),
            address = DemoAddresses.THIS_DEVICE,
            prefs = get(),
            identity = get(),
            scope = scope,
            confined = Dispatchers.Main,
        )
    }
    single(createdAtStart = true) {
        DemoContact(air = get(), localServer = get(), scope = scope).also { it.start() }
    }
}
