package com.bluechat

import com.bluechat.data.ble.IosBlePeripheralServer
import com.bluechat.demo.DemoModeSettings
import com.bluechat.demo.IosDemoModeSettings
import com.bluechat.demo.demoModule
import com.bluechat.di.iosModule
import com.bluechat.di.sharedModule
import com.bluechat.domain.messaging.IncomingMessageCoordinator
import com.bluechat.domain.notification.IosAppBadge
import com.bluechat.domain.repository.BlePeripheralServer
import org.koin.core.context.startKoin
import org.koin.dsl.module

/**
 * Starts the app's process-wide parts. Called from `AppDelegate`'s
 * `didFinishLaunchingWithOptions`, including when iOS relaunches the app in the background
 * for Bluetooth, which shows no UI.
 *
 * @param restoredPeripheralManagers the launch option `bluetoothPeripherals`: the restore
 *   identifiers of the peripheral managers iOS relaunched the app for (state restoration).
 */
fun initKoin(restoredPeripheralManagers: List<String>) {
    // Read before Koin starts: demo mode decides which Bluetooth objects get bound.
    val demoMode = IosDemoModeSettings()

    val koin = startKoin {
        modules(iosModule, sharedModule, module { single<DemoModeSettings> { demoMode } })
        // Last, so its simulated Bluetooth overrides the real bindings (debug builds only).
        if (demoMode.isActive) modules(demoModule())
    }.koin

    // First, so a server iOS relaunched us for gets its manager back during launch.
    // (In demo mode the server is the simulated one, and there is nothing to restore.)
    (koin.get<BlePeripheralServer>() as? IosBlePeripheralServer)?.onAppLaunch(restoredPeripheralManagers)

    // Must run for the whole process lifetime, not just while a chat screen is open,
    // otherwise inbound messages are dropped before anything can store them.
    koin.get<IncomingMessageCoordinator>().start()
    koin.get<IosAppBadge>().start()
}
