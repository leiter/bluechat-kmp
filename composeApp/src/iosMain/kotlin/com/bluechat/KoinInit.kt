package com.bluechat

import com.bluechat.demo.DemoModeSettings
import com.bluechat.demo.IosDemoModeSettings
import com.bluechat.demo.demoModule
import com.bluechat.di.iosModule
import com.bluechat.di.sharedModule
import com.bluechat.domain.messaging.IncomingMessageCoordinator
import org.koin.core.context.startKoin
import org.koin.dsl.module

fun initKoin() {
    // Read before Koin starts: demo mode decides which Bluetooth objects get bound.
    val demoMode = IosDemoModeSettings()

    val koin = startKoin {
        modules(iosModule, sharedModule, module { single<DemoModeSettings> { demoMode } })
        // Last, so its simulated Bluetooth overrides the real bindings (debug builds only).
        if (demoMode.isActive) modules(demoModule())
    }.koin

    // Must run for the whole process lifetime, not just while a chat screen is open,
    // otherwise inbound messages are dropped before anything can store them.
    koin.get<IncomingMessageCoordinator>().start()
}
