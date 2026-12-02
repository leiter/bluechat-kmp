# Bluechat-KMP — On-Device Test Findings

**Date:** 2026-11-14
**Branch:** `dev` (at `b59f670`, Phase 8 merge)
**Devices:** Pixel 7a — Android 17 / SDK 37 · Pixel 2 — Android 11 / SDK 30
**Method:** Real two-phone BLE testing over ADB (install, drive UI, logcat, Room DB dumps)

---

## Summary

At the start of testing, BLE chat was **completely non-functional** on both phones. Three
independent blocking defects were found, root-caused and fixed (commit `f738853`). After
those fixes the full round trip works: discovery → connect → client→server → server→client →
group broadcast → notifications → persistence across restarts.

Five further defects remain open. They are listed below in priority order.

> **Status, 2026-11-19:** #1–#14 are all fixed. #12 was closed by B5 (scan results age out)
> and #14 by C2 (only the server role mirrors into `broadcast`). Two **new** defects, **#15**
> and **#16**, were found the same day while verifying E4/B5/C3 on two phones — see the
> section at the end. **#15 is fixed and re-verified on device**; **#16 is fixed in code (2026-12-02) but not yet
> re-verified on device.**

---

## Fixed (commit `f738853`)

| # | Defect | Root cause |
|---|--------|-----------|
| 1 | Hard crash on Android ≤ 11; scanning silently dead | Manifest declared only API 31+ permissions; `BLUETOOTH` / `BLUETOOTH_ADMIN` missing although `minSdk = 24` |
| 2 | Every outgoing message marked `Failed` | kable's `write()` defaults to `WriteType.WithoutResponse`; the characteristic only declares `PROPERTY_WRITE` |
| 3 | Server→client delivery impossible | Message characteristic exposed a custom descriptor instead of the standard CCCD `0x2902` |

---

## Remaining defects

> **Status: all fixed and re-verified on device** (commit below). Each entry keeps the original
> diagnosis, followed by what was changed. Two further defects (#9, #10) were found while
> fixing these.

### 4. Incoming messages are dropped unless that chat screen is open — **highest priority** — FIXED

**Where:** `AndroidBlePeripheralServer.kt` (`_incomingMessages`), `ServerChatViewModel.kt` /
`ChatViewModel.kt` (`init` collectors)

`_incomingMessages` is a `MutableSharedFlow(extraBufferCapacity = 64)` with **`replay = 0`**.
Its only collector lives in `ServerChatViewModel.init`, which exists only while that specific
client's chat screen is composed. `tryEmit` on a SharedFlow with no subscriber discards the
value.

**Observed:** A message sent at 13:00:07 reached the GATT server
(`onCharacteristicWriteRequest` logged) but was never stored and never notified. The Room
database was empty. The message is lost permanently. A second message, sent while the screen
was open, arrived and persisted correctly.

**Consequence:** Phase 8's push-notification feature can only fire while the user is already
looking at that exact conversation — i.e. precisely when a notification is not needed. Any
message arriving while the app is backgrounded, on the device list, or in a different
conversation is silently lost.

**Fixed by:** new `IncomingMessageCoordinator` (`domain/messaging/`), an application-scoped
singleton started from `BluechatApp.onCreate()` / `initKoin()`. It owns the only subscription to
both inbound flows, persists every message exactly once and raises the notification. The three
chat ViewModels no longer subscribe at all — they only read from Room. Inbound server traffic is
also mirrored into the `broadcast` thread so Group Chat shows the whole conversation.

Also fixed alongside it: `KableCentralController.incomingMessages` was a `get()`-backed property
resolving `peripheral?.observe(...) ?: emptyFlow()` once at collection time. Collected before a
connection existed it returned `emptyFlow()` permanently. It is now a `flatMapLatest` over a
`StateFlow` of the current connection, and carries the device id so the coordinator knows which
conversation a payload belongs to.

**Re-verified:** with the server sitting on the Server Mode screen (not the client's chat), a
message from the Pixel 2 was persisted to both `40:4E:36:A1:A6:5A` and `broadcast`, and raised a
notification. Before the fix this exact scenario lost the message silently.

---

### 5. Scan and connect errors are swallowed — FIXED

**Where:** `KableCentralController.kt:79` — `.catch { /* scan ended or error */ }`

The scan flow's `catch` discards the throwable. This is why defect #1 presented as "scanning
does nothing" with no error in the UI *or* in logcat — the hardest possible failure to
diagnose. Connection failures behave the same way: after the 3 retry attempts are exhausted
the UI shows only a red status dot with no explanation.

**Fixed by:** `BleController` now exposes `lastError: StateFlow<String?>`. The scan `catch`
records the throwable instead of discarding it, and an exhausted connect records a reason.
`DeviceViewModel` and `ChatViewModel` fold it into their UI state, and both screens render it.
A "service not found" failure gets a specific message naming the stale-GATT-cache cause and the
unpair recovery, since the raw exception tells the user nothing.

**Re-verified:** a failed connect now reads *"Connection failed after 3 attempts: Disconnect
detected"* on the chat screen instead of showing only a silent red dot.

---

### 6. `DeviceScreen` is not wrapped in a `Scaffold`/`Surface` — FIXED

**Where:** `DeviceScreen.kt:36` — a bare `Column` with `padding(16.dp)`

Two user-visible symptoms from one cause:

- **The settings gear is untappable at its visual centre.** The top row is drawn under the
  system status bar (no inset handling), so the status bar consumes the touch. Tapping ~50 px
  lower was required to open Settings.
- **The screen renders light while every other screen is dark.** With no themed `Surface`
  background, the light `windowBackground` from `styles.xml` shows through.

**Fixed by:** wrapping the screen in a `Scaffold` with a `TopAppBar` that carries the title and
the settings action, matching every other screen.

**Re-verified:** the screen is now dark and sits below the status bar, and the gear opens
Settings when tapped at its visual centre.

---

### 7. Display name does not apply until the app is restarted — FIXED

**Where:** `AndroidBlePeripheralServer.kt` — `currentDisplayName`, `startAdvertising()`

The preference saves correctly (verified in `shared_prefs/bluechat_prefs.xml`), and after an
app restart the new name *is* advertised. Within a single session it is not.

Two contributing problems:

- `bluetoothAdapter.name = currentDisplayName` is applied asynchronously by the Bluetooth
  stack, but `startAdvertising()` builds and starts the advertisement immediately afterwards,
  so the payload still carries the old name.
- `currentDisplayName` is a non-`@Volatile` `var` written from a `Dispatchers.Default`
  coroutine and read from the main thread — no happens-before guarantee.

**Also note:** this writes the **phone's system-wide Bluetooth name**. During testing both
phones were silently renamed to "Bluechat" and stayed that way after the app was closed. The
original name should be restored when advertising stops.

**Fixed by:** `currentDisplayName` is now `@Volatile`; `startAdvertising()` sets the adapter name
and waits (polling, capped at ~1s) for the stack to report it back before building the
advertisement; `stopAdvertising()` restores the adapter name that was in place before we first
overwrote it.

**Re-verified:** changing the name and starting the server **without restarting the app** now
advertises the new name, and stopping the server puts the phone's original name back.

---

### 8. Keyboard pans the whole window instead of resizing — FIXED

**Where:** `MainActivity` (no `windowSoftInputMode`), `ChatScreen.kt` (no IME insets)

When the IME opens, the entire window is panned upward: the top app bar (with the
Disconnect button and connection status dot) and the message list scroll off-screen. During
testing this made a sent message appear not to render at all until the keyboard was dismissed.

**Fixed by:** `android:windowSoftInputMode="adjustResize"` on `MainActivity` plus
`Modifier.imePadding()` on the chat content column.

**Re-verified:** with the keyboard open the top bar and the message list both stay on screen.

---

## Found while fixing the above

### 9. Any display name longer than ~8 characters broke advertising outright — FIXED

**Where:** `AndroidBlePeripheralServer.startAdvertising()`

Masked by defect #7: because the name never actually changed from the 8-character default
"Bluechat", the advertisement happened to fit. The moment a real name was applied, advertising
failed with `ADVERTISE_FAILED_DATA_TOO_LARGE` (code 1) and Server Mode just showed "Error".

A 128-bit service UUID consumes 18 of the 31 advertisement bytes, leaving no room for the name.

**Fixed by:** the name moved to the **scan response**, which has its own 31-byte budget, while
the service UUID stays in the advertisement so scan filters still match. The name is also
clamped to 26 characters. `AdvertiseCallback.onStartFailure` codes are now mapped to readable
text and surfaced through a new `BlePeripheralServer.lastError`, which `ServerViewModel` shows
instead of the hardcoded "Failed to start server".

**Re-verified:** a 24-character display name advertises successfully and is discovered in full
by the other phone.

### 10. ViewModels released application-scoped singletons — FIXED

**Where:** `DeviceViewModel.onCleared()`, `ServerViewModel.onCleared()`

Both called `release()` on their injected dependency. `BleController` and `BlePeripheralServer`
are Koin `single`s, so navigating away from the device list or the server screen cancelled the
singleton's `CoroutineScope` for the remaining life of the process, leaving scanning and
messaging permanently dead.

**Fixed by:** removing both `onCleared()` overrides, with a comment explaining why.

**Re-verified:** scanning still finds the peer after opening a chat and navigating back.

---

## Environmental notes — not app bugs, but worth handling

- **Stale GATT cache on bonded devices.** The two phones are bonded, so Android served a
  cached GATT database (17 ms "discovery" vs 1.6 s for a real one) that predated Bluechat's
  service, and the central could not find it. Toggling Bluetooth does **not** clear this for a
  bonded device. Real users will hit this; consider the `BluetoothGatt.refresh()` workaround
  or documenting unpair-to-recover.
- **Location services must be on for BLE scanning below API 31.** Location was off on the
  Pixel 2 and scanning returned zero results. Now that defect #5 is fixed the scan failure is at
  least reported instead of looking like an empty room, but the app still does not check the
  location-services setting up front.

---

## Found while implementing E1 (2026-11-17)

### 11. Leaving the Server Mode screen stopped the server — FIXED

**Where:** `App.kt`, the `"server"` destination's `onBack`

`onBack` called `viewModel.stopServer()` before popping the back stack, so backing out of
Server Mode tore down advertising. Harmless while nothing survived backgrounding anyway;
directly at odds with a foreground service that exists to keep the session alive.

**Fixed by:** `onBack` now only pops. Stopping is explicit -- the Stop Server button or the
notification's Stop action.

**Re-verified:** with the server running, pressing Back and then Home left
`isForeground=true types=0x00000010` and the Pixel 2 still discovered and connected to the
backgrounded app.

### 12. The scan list is never cleared between scans — FIXED (B5, 2026-11-18)

**Where:** `DeviceViewModel` / `KableCentralController.scannedDevices`

After the server stopped advertising, a fresh scan on the Pixel 2 still listed "Bluechat" at
-57 dBm. Force-stopping the app and scanning again returned nothing, confirming the entry was
stale state rather than a live advertisement.

**Consequence:** the device list shows peers that are no longer reachable, and tapping one
leads to a connect attempt that can only fail. Worth clearing on `startScan()`, and worth
ageing entries out by `lastSeenAt` once B5 (presence) lands.

**Fixed by:** B5. Every scan result now carries `lastSeenAt`, and the running scan drops
entries not seen for 30 s (`BleDevice.NEARBY_WINDOW_MILLIS`). **Not yet re-verified on a
device.**

---

## Platform behaviour worth knowing

- **Android 14+ lets users swipe away a foreground-service notification** without stopping the
  service. Observed directly: the "Bluechat is active" notification was dismissed while
  `dumpsys` still reported `isForeground=true`, and it reappeared on the next session change.
  The service is not harmed by this, but the user can lose their only visible handle on it, so
  E5 (connection-state UX) should surface session state in-app as well.

---

## Merge verification (2026-11-17)

Both phones had their app data cleared first: the pre-merge Phase A build left a database
stamped version 3 containing `peers` rather than `favorite_devices`, which no migration can
repair.

| Check | Result |
|-------|--------|
| Database created fresh | version 6, tables `chat_messages`, `favorite_devices`, `pending_messages`, `peers` |
| MTU still negotiated | `resulted MTU 517` on connect |
| Long message still framed | 316 characters sent client->server across 5 writes, stored intact |
| Stable identity | message keyed on peer id `aae7d13c-...`, `peers` row populated |
| Foreground service (E1) | `isForeground=true types=0x00000010` while backgrounded |
| Phase 9 favourites | star control and Favourites section render on the device list |
| Phase 9 signal strength | RSSI bars render in the chat top bar, fed by the merged controller |
| Phase 9 date separators | "Today" separator renders |
| **Read receipt round trip** | server's message reached `deliveryStatus=Read` with `readAt` set once the client displayed it |

### 13. Server-side sends did not record the id they put on the wire — FIXED during the merge

**Where:** `ServerChatViewModel.sendMessage`, `BroadcastChatViewModel.sendMessage`

Both generated a `messageId` for the wire but inserted the row without setting `messageUuid`,
so an inbound read receipt had no row to match and `updateMessageStatusByUuid` silently
updated nothing. Phase 9 never hit this because it only ever implemented the client side.

**Fixed by:** persisting `messageUuid = messageId` on both paths.

**Re-verified:** the round trip in the table above only passes with this fix.

### 14. Inbound messages are still mirrored into `broadcast` on the client — FIXED (C2, 2026-11-18)

A message received by the *client* is stored twice: once under the peer's conversation and once
under `broadcast`. That mirroring exists so Server Mode's Group Chat shows the whole
conversation, but the client has no Group Chat screen, so on that side it is pure duplication.
Confirmed during merge testing; unchanged behaviour, not a merge regression. It is one of the
open decisions listed against Phase C.

**Fix (C2, 2026-11-18).** `IncomingMessageCoordinator` now tags each inbound message with the
role it arrived on (`Role.SERVER` / `Role.CLIENT`) and mirrors into `broadcast` only for the
server role. Making the chat list the home screen forced this: the duplicate row was harmless
while the client had no screen that showed it, but the derived chat list would have rendered it
as a phantom "Group Chat" conversation on a device with no group. Verified by unit tests; not
re-checked on a phone.

---

## Found verifying E4 / B5 / C3 on two phones (2026-11-19)

**Devices:** Pixel 7a — Android 17 / SDK 37 (server role) · Pixel 2 — Android 11 / SDK 30
(client role). Build: `dev` at `0eb7cc5`, both installed from the same APK after `pm clear`.

### 15. The GATT server never learns the negotiated MTU — server→client text never arrives — FIXED (2026-11-19)

**What was seen.** Client→server messaging works. Server→client messaging does not: a reply
typed on the server's chat screen is persisted, marked **Sent**, and never reaches the client.
Reproduced with a two-character message, so it is not a long-payload problem. No error is
raised anywhere: `sendTo` finds the device, `notifyCharacteristicChanged` is called, the
status goes to `Sent`.

**Evidence.** Across the whole session, `AndroidBlePeripheralServer.onMtuChanged` **never
fired** — the only `BlePeripheralServer` lines are `Advertising started successfully`, one
`onConnectionStateChange`, and the inbound `onCharacteristicWriteRequest`s. Meanwhile the
central's side logs `onConfigureMTU() - Device=E8:D5:2B:72:7C:5A mtu=517 status=0`, so the
negotiation itself succeeds.

The comment on `clientMtu` says "Android reports it through `onMtuChanged` only when the
central asks for a change, so absence means the 23-byte default". The central *did* ask, and
the callback still did not arrive. The consequence is that `maxFrameSizeFor` returns
`23 - 3 = 20` bytes, and after the 10-byte frame header that is **10 payload bytes per
notification**. Android 17 runs the Rust GATT stack (`bluetooth_private_gatt::gatt::ffi` in
the log), which is the likely reason the server-side callback is not delivered.

**Not fully explained.** Two shorter envelopes *do* get through on the same path at the same
frame size: the `profile` announcement (the client learns the name "SevenA" over GATT, not
from the advertisement) and C3's `read` receipts (two of the client's messages reached
`Read`). Why ~9–11 frames survive and ~13 do not is a hypothesis — frame loss under 8 ms
pacing — that has not been measured. What is certain is that the server is framing at the
23-byte default rather than the negotiated 517.

**Fix (2026-11-19), three parts, all in `AndroidBlePeripheralServer`.**

1. **Learn the MTU from the traffic instead of only from the callback.** The client sizes its
   own writes to the MTU it negotiated, so an inbound frame of *n* bytes proves the link
   carries at least `n + 3`. `learnMtuFromWrite` raises `clientMtu` to that, and only ever
   upwards — it is a bound observed to work in the other direction, never a guess.
   `onMtuChanged` is kept for the platforms where it does arrive. On device the assumed MTU
   now climbs 23 → 103 → 169 within seconds of connecting.
2. **Send each frame with the API 33+ call and wait for the acknowledgement.**
   `notifyCharacteristicChanged(device, characteristic, confirm, value)` takes the payload as
   an argument and returns a status, so a refused notification is visible; the pre-33 path
   keeps `setValue` plus the boolean call. Each frame then waits for
   `onNotificationSent` before the next is sent, and sends are serialised so only one
   notification is in flight per server. That replaces the fixed 8 ms pause, which only
   guessed at when the stack was ready and is how frames went missing mid-message.
3. **Fail loudly.** `sendEnvelope` throws instead of returning, `sendTo` throws when the
   address is not in `connectedDevices`, and the profile announcement logs its own failures
   (the project's defect-#5 rule). Receipts and group sends stay best-effort and only log.

**Re-verified on device (2026-11-19).** Client→server and server→client both work, including
an 80-character reply that spans several frames. The profile announcement now succeeds —
previously it was sent at the 23-byte default before any inbound write had raised the MTU,
and its loss split the client's history across two conversations (one keyed on the MAC, one
on the peer id). Both ends now hold a single conversation keyed on the peer id, and C3
receipts show `✓✓`.

**Carried over the `PeripheralServerCore` move (2026-12-02).** The refactor that pulled the
server logic into the shared core was branched before this fix and reintroduced both halves of
the defect — `onMtuChanged` as the only MTU source, and a fixed 8 ms pause instead of the
acknowledgement. Resolving that merge re-applied the fix on top of the new structure: the MTU
inference and the ACK-paced `notifyFrame` live in `AndroidBlePeripheralServer`, serialisation
is now the core's own send lock, and parts 3's "fail loudly" is the core's `Mode.Required`.
Compiles and the 125 commonTest tests pass; **not re-verified on two phones since the move.**

**What the fix does not cover.** A send to a peer the server *wrongly believes* is connected
still reports `Sent`: with the client disconnected, the server took the notification without
complaint because it had never been told the client was gone. That is **#16**, not #15 — the
honesty added here extends only to failures the stack actually reports.

### 16. After a client disconnect and reconnect, the link is a zombie — FIXED IN CODE, NOT RE-VERIFIED

**What was seen.** Tapping **Disconnect** on the client and reconnecting to the same server
from the picker leaves both sides *believing* they are connected — the client shows the chat
screen, the server still shows "Connected Clients (1)" — while **nothing flows in either
direction**. A message sent from the client after reconnecting stays at `…` (Sending) and
never resolves.

**Evidence.** The server logged `onConnectionStateChange` exactly once, for the original
connection. Neither the disconnect nor the reconnect produced a callback, and no
`onCharacteristicWriteRequest` arrived after the reconnect. On the client side the reconnect
looks healthy: `configureMTU(517) status=0` and RSSI polling continues every 2 s.

This was found while investigating #15 and has not been isolated further. It is separate from
#15: #15 is one direction failing on a live link, #16 is both directions failing on a link
both ends still report as up.

**Root cause (from the code, 2026-12-02; not yet confirmed on a device).** Three defects in
`KableCentralController`'s connection lifecycle, any of which leaves this picture:

1. **A slow disconnect wiped the next connection.** `disconnect()` cleared its state only
   *after* kable's `disconnect()` returned, which waits for the stack. Reconnecting in that
   window installed a new peripheral, and then the old `disconnect()` resumed and set the
   current connection to null. The chat still said Connected (the new peripheral's state was
   fine), but inbound messages follow the current connection, which was now gone.
2. **The disconnect ran in the chat's `viewModelScope`.** Leaving the chat clears that
   ViewModel, which could cancel the disconnect part-way and skip the same clean-up.
3. **A second connect never closed the first.** Leaving a chat with the system back gesture
   does not disconnect; picking the server again then opened a second GATT client to the same
   device over the same link, which explains why the server saw no connection callback at all.

And a write into such a link waited forever, which is why the message sat at "Sending".

**Fix (branch `fix-16-zombie-link`).** Each connection is a `Link`; everything that belongs to
one checks that it is still the current link before acting. `disconnect()` detaches the link
*before* it suspends, so nothing that resumes later can touch a newer one, and the chat calls
`disconnectIntentionally()`, which runs in the controller's own scope. `connect()` closes any
previous link before the new one connects. Every write frame has a 5 s deadline: an
unacknowledged one fails the message (Failed, not Sending) and drops the link, which starts
the auto-reconnect on a fresh peripheral. Six tests in `KableCentralControllerTest`, against
fake kable peripherals; reverting fix 1 or 3 makes them fail.

**Re-verify on two phones.** Disconnect and reconnect quickly, several times; leave the chat
with the back gesture and reconnect; then send both ways. Collect
`adb logcat -s Bluechat/Central BlePeripheralServer` on both: the client logs every connect,
disconnect, dropped link and reconnect, and says when it closes a previous link first. If a
write ever times out, the zombie is still possible at the stack level, and the log shows
whether the reconnect recovered it.
