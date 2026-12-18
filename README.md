# Bluechat-KMP

Peer-to-peer chat over Bluetooth Low Energy, without servers, accounts or internet. Built
with Kotlin Multiplatform and Compose Multiplatform for Android and iOS.

A device can act in either BLE role:

- **Central (client):** scans for nearby Bluechat devices, connects and chats one-to-one.
- **Peripheral (server):** advertises a GATT service, accepts several clients and chats with
  each one or with all of them (group/broadcast chat).

On top of the transport the app is a regular chat app: a conversation list as the home
screen, contacts tied to a stable per-install identity (not the MAC address), message
history persisted in Room, presence (who is connected or nearby right now), delivery and
read receipts in both directions, typing indicator, an outbox with retry, auto-reconnect
(with a Connect button in the chat for when it gives up), per-conversation notifications that
open the chat, and an Android foreground service that keeps the session alive in the
background. A server advertises its display name, so the picker can name a device before
anyone connects to it.

## Status

| Area | Android | iOS |
|---|---|---|
| App builds and launches | Yes | Yes, in the simulator (2026-11-18). Not run on a device |
| Central role (scan, connect, chat) | Verified on two phones | Not verified on a device (the simulator has no Bluetooth) |
| Peripheral role (GATT server) | Verified on two phones | `CBPeripheralManager` implementation, not verified on a device |
| Background operation | Foreground service (E1) | Not yet (BLE background modes are task F2) |

Android is the primary platform and the only one tested on real devices. See
[`doc/device-test-findings.md`](doc/device-test-findings.md) for what was tested and how.

## Prerequisites

- **A JDK 17 toolchain for the kable build** (`jvmToolchain(17)`). Android Studio's bundled
  JBR 21 runs Gradle fine but doesn't satisfy this. The kable setup below makes Gradle
  download JDK 17 itself.
- **Android SDK** with compileSdk 36. Put its path in `local.properties` (`sdk.dir=...`), or
  open the project once in Android Studio, which writes the file for you.
- **Xcode** for the iOS app.
- **kable** checked out next to this repo, see below.

### kable (required, sibling checkout)

The BLE transport is [kable](https://github.com/JuulLabs/kable), included as a Gradle
**composite build** (`includeBuild("../kable")` in `settings.gradle.kts`) instead of as a
Maven dependency. The project needs `AndroidPeripheral.requestMtu` and
`maximumWriteValueLengthForType` for MTU negotiation.

Use commit **`dbb7599`** (`dbb75996baf92fe4642f10b9a4518cf4ab572b96`, tag `0.42.0` plus two
maintenance commits). It matches this project's toolchain (Gradle 9.2.1, Kotlin 2.2.21).
Later tags need Gradle 9.6+ and AGP 9, and the build fails with
*"Minimum supported Gradle version is 9.6.0"*.

```bash
cd ..                       # the directory that contains bluechat-kmp
git clone https://github.com/JuulLabs/kable.git
cd kable && git checkout dbb75996baf92fe4642f10b9a4518cf4ab572b96
```

Then add Gradle's toolchain resolver to `../kable/settings.gradle.kts`, after the
`pluginManagement { … }` block. Gradle then downloads JDK 17 into `~/.gradle/jdks` on the
first build:

```kotlin
// Local (bluechat-kmp): lets Gradle download the JDK 17 toolchain kable requires.
plugins {
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}
```

Commit it on a local branch so a later checkout can't lose it, e.g. **`bluechat-pin`**
(`dbb7599` + one commit with the snippet):

```bash
git switch -c bluechat-pin
git commit -am "Add foojay toolchain resolver for bluechat-kmp"
```

**This edit is only needed when no JDK 17 is installed.** On the current dev machine the
system JDK *is* 17, so `../kable` sits on plain `main` at `dbb7599` with no local commit and
the build works as is (checked 2026-11-19). If you install any JDK 17 (e.g. Temurin via
IntelliJ → *Download JDK*), Gradle detects it and the snippet is unnecessary.

## Build and run

```bash
./gradlew :composeApp:assembleDebug                 # Android APK
./gradlew :composeApp:installDebug                  # install on a connected device
./gradlew :shared:testDebugUnitTest                 # unit tests (191 in commonTest, on the JVM)
./gradlew :shared:compileKotlinIosSimulatorArm64    # check that the iOS code compiles
```

**iOS:** open `iosApp/iosApp.xcodeproj` in Xcode and run it on a simulator. A build phase
calls `./gradlew :composeApp:embedAndSignAppleFrameworkForXcode`, which builds the
framework. The phase finds a JDK by itself (a valid `JAVA_HOME`, else Android Studio's
bundled JBR), because Xcode does not load your shell profile. The first build takes several
minutes. To run on a physical iPhone, set a Development Team in the target's *Signing &
Capabilities* first. The project ships with none.

From the command line:

```bash
xcodebuild -project iosApp/iosApp.xcodeproj -scheme iosApp -configuration Debug \
  -destination 'platform=iOS Simulator,name=iPhone 17' build
```

**Testing BLE** needs two physical devices, because emulators and simulators have no
Bluetooth. Start **Server Mode** on one phone, then use **New chat** on the other to scan and
connect.

**Demo mode** (debug builds only) runs the app on a simulated Bluetooth link with a scripted
"Demo Contact", so it can be used in a simulator or emulator. Switch it on in **Settings →
Developer → Demo mode** and restart the app. On the iOS simulator you can also start it
directly: `xcrun simctl launch booted com.bluechat.ios -demo_mode YES`. Then:

- **New chat** lists Demo Contact; connect and write to it. It reads (read receipt) and answers.
- **Server Mode**: Demo Contact joins your server after two seconds and says hello.
- A message containing **"long"** gets a reply spread over many frames.
- A message containing **"later"** is answered after ten seconds: leave the chat or background
  the app to see the notification, and tap it to open the chat.

Everything except the Bluetooth link is the real app, including the database: demo
conversations stay in it until you delete them. Demo mode proves nothing about the radio.

**iOS UI tests** (`iosApp/iosAppUITests`) click through those flows in demo mode — chat as a
client, the long reply, Server Mode, and a notification tap from the foreground and from the
background — plus the iPad two-pane layout and the keyboard cases (rename dialog, contact
search, settings field, tap-to-dismiss). Eleven tests; a run takes about 2.5 minutes. Run
them on the iPhone *and* the iPad simulator (`testTwoPaneKeepsListBesideChat` is iPad-only):

```bash
xcodebuild test -project iosApp/iosApp.xcodeproj -scheme iosApp \
  -destination 'platform=iOS Simulator,name=iPhone 17 Pro'
```

## Troubleshooting

| Symptom | Cause / fix |
|---|---|
| `Minimum supported Gradle version is 9.6.0` | `../kable` is on a newer commit. Check out `dbb7599`. |
| `Cannot find a Java installation ... languageVersion=17` | The foojay snippet is missing from `../kable/settings.gradle.kts`. See the kable setup. |
| Gradle cannot download dependencies (`No route to host`) but `curl` can | The JVM prefers IPv6. Add `systemProp.java.net.preferIPv4Stack=true` to `~/.gradle/gradle.properties`. |
| Scan finds nothing on Android ≤ 11 | Location services must be switched on for BLE scanning below API 31. |
| Connect fails with "service not found" between paired phones | Android serves a stale GATT cache for bonded devices. Unpair the phones. |
| App crashes after switching branches | The database is wiped on a schema change, but a mismatched install can still break. Run `adb shell pm clear com.bluechat`. |

## Project layout

```
composeApp/   Android/iOS app shell: App.kt (NavHost), MainActivity, BluechatApp,
              foreground service (Android), MainViewController + KoinInit (iOS)
shared/       all real code, in commonMain unless it is platform-specific
  data/ble/        kable central controller, Android/iOS GATT servers, GATT UUIDs, MTU
  data/protocol/   wire format: Frame/Reassembler (chunking), Envelope/ProtocolCodec (JSON)
  data/db/         Room KMP database, DAOs, entities
  data/repository/ repository implementations
  domain/          models, repository interfaces, IncomingMessageCoordinator, BleSessionMonitor
  presentation/    screens, ViewModels, UI state, shared components
  di/              Koin modules (shared + per-platform)
iosApp/       Xcode project
doc/          design and working notes
```

## Documentation

| Doc | What it covers |
|---|---|
| [`doc/roadmap.md`](doc/roadmap.md) | **Start here for status.** Phases A–F with status per task, deferred items, dated decision log |
| [`doc/device-test-findings.md`](doc/device-test-findings.md) | Two-phone test report: each defect with root cause, fix and re-verification, plus platform pitfalls |
| [`doc/plan.md`](doc/plan.md) | Architecture reference (layers, routes, wire protocol, GATT profile, database, platform boundaries) plus the Phase 1–8 build history |
| [`CLAUDE.md`](CLAUDE.md) | Working rules, architecture pointers and traps, written for AI coding assistants but useful to anyone |

## Tech stack

Kotlin 2.2.21 · Compose Multiplatform 1.10.1 (Material 3) · kable (composite build) ·
Room KMP 2.7.1 + bundled SQLite · Koin 4.1.0 · Navigation Compose (KMP) · kotlinx.serialization ·
kotlinx.coroutines · Gradle 9.2.1 · AGP 8.12.2 · minSdk 24, targetSdk 35, compileSdk 36.
