import SwiftUI
import UIKit
import ComposeApp

@main
struct iOSApp: App {
    @UIApplicationDelegateAdaptor(AppDelegate.self) private var appDelegate

    var body: some Scene {
        WindowGroup {
            ContentView()
        }
    }
}

/**
 * Starts Kotlin here rather than in `iOSApp.init`, because only the delegate sees the launch
 * options: when iOS relaunches the app in the background for Bluetooth (state restoration),
 * `bluetoothPeripherals` names the server to restore, and its manager has to be recreated
 * before launch finishes. This is also still early enough for the notification-center delegate
 * that `IosMessageNotifier` installs.
 */
final class AppDelegate: NSObject, UIApplicationDelegate {
    func application(
        _ application: UIApplication,
        didFinishLaunchingWithOptions launchOptions: [UIApplication.LaunchOptionsKey: Any]? = nil
    ) -> Bool {
        let restored = launchOptions?[.bluetoothPeripherals] as? [String] ?? []
        // Kotlin/Native exports `initKoin()` as `doInitKoin()`: Objective-C reserves the
        // `init` prefix for initializers.
        KoinInitKt.doInitKoin(restoredPeripheralManagers: restored)
        return true
    }
}
