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

> **Status, 2026-12-04:** the robustness batch **and** the UI/theme/a11y batch are now
> re-tested on two phones — every box passes, see "Re-test on two phones" near the end. The
> same run verified #16's 5 s write deadline on hardware for the first time, and found two new
> defects, **#20** (a dismissed banner never comes back) and **#21** (a scan error stays on
> screen after its cause is fixed). **Both were fixed and verified on two phones the same
> day.** Open follow-up: the Bluetooth on/off error behaviour wants a rethink as a whole, not
> just per banner — see the Deferred table in the roadmap.
>
> **Status, 2026-12-03:** #1–#19 are all fixed; #15–#19 are verified on two phones.
>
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

### 16. After a client disconnect and reconnect, the link is a zombie — FIXED, RE-VERIFIED ON TWO PHONES (2026-12-03)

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

**Re-verified on two phones (2026-12-03).** Pixel 7a (Android 17, server) + Pixel 2
(Android 11, client), build `41e87bc`. All three causes exercised; no zombie in any of them.

| Cause | What was done | Log evidence |
|---|---|---|
| 1. Slow disconnect wiped the next connection | Disconnect → reconnect, several times, as fast as the UI allows | every cycle paired on the server (`newState=0` then `=2`); one reconnect hit `connect attempt 1 failed: Disconnect detected` and the retry connected 1.7 s later |
| 2. Disconnect ran in the chat's `viewModelScope` | Disconnect from inside the chat screen | clean teardown, server saw it every time |
| 3. A second connect never closed the first | Back out of the chat **without** disconnecting, then tap the server in the picker again on a live link | `connect … (closing the previous link to … first)` → `connected, frame size 514`, traffic uninterrupted |

The old symptom was unmistakable by contrast: on 2026-11-19 the server logged
`onConnectionStateChange` exactly **once for the whole session**. On 2026-12-03 every
disconnect and reconnect produced its pair. Cause 3's re-connect produces *no* server
callback — correct, because the GATT client is closed and reopened over the same ACL link —
but writes keep arriving, where before the server went deaf.

Verified alongside, on the same run: #15 again (bidirectional, multi-frame, MTU inference
climbing 103 → 167 per link), the outbox (messages composed while disconnected are stored
`Queued`, then drain by themselves within ~1.5 s of the next connect — including one queued
the previous day, across an app restart), read receipts (✓✓), and **the server marking a send
`Failed`** when the client is gone, which is part 3 of the #15 fix and had never been seen on
a device before.

**Not covered.** The 5 s write deadline never fired: the client notices the drop faster than
a human can type, so the message is stored `Queued` rather than attempted and failed. It
remains verified only by `KableCentralControllerTest`.

---

## Found verifying the #16 fix on two phones (2026-12-02 and 2026-12-03)

Pixel 7a (Android 17, server) + Pixel 2 (Android 11, client), build `41e87bc`. The #16
verification itself is written up under #16 above.

### 17. The server never recovers from a Bluetooth off/on cycle, and says it has — FIXED AND VERIFIED (2026-12-03)

**Found 2026-12-03**, while testing the write deadline for #16 by turning Bluetooth off on
the server phone.

**What was seen.** Turning the *server* phone's Bluetooth off and on again leaves
`AndroidBlePeripheralServer` permanently dead while its UI claims to be healthy:

| Server UI claims | Reality |
|---|---|
| "Advertising" | `dumpsys bluetooth_manager`: **zero** ongoing advertising sets |
| "Connected Clients (1)", `40:4E:36:A1:A6:5A` | the link died minutes earlier; the client logged `dropped: Unknown(status=21)` |

No client can discover the server again, so the client's auto-reconnect loops until it gives
up (`reconnect attempt 1…5`, all failing) against a server that no longer exists. The app
process is alive the whole time and logs nothing at all about the radio going away.

**Root cause (from the code).** There is no `BluetoothAdapter.ACTION_STATE_CHANGED` receiver
anywhere in the project — `STATE_OFF` appears nowhere — and `BleSessionMonitor` is by design
"a passive observer: it never starts or stops either role". So when the adapter goes off:
the stack tears down the advertiser and the GATT server; Android delivers **no**
`onConnectionStateChange` for the client lost that way, so `core.clientGone()` never runs and
the client list keeps its entry; `_serverState` is only ever written by `startAdvertising`
and `stopAdvertising`, so it stays `Advertising`. When the adapter returns, nothing re-opens
the GATT server or restarts advertising.

This is the mirror image of #16: #16 was a client-side zombie, #17 is a server-side one. The
central degrades far better — when the *client's* radio was cycled during the same session,
kable surfaced `Bluetooth was STATE_OFF, but STATE_ON was required` and the reconnect loop
recovered on attempt 5.

**Workaround before the fix.** Stop Server, then Start Server. That path had its own bug:
`gattServer.close()` threw `DeadObjectException`, because the binder behind the handle dies
with the adapter.

**Fix (2026-12-03), in `AndroidBlePeripheralServer`.** iOS needed nothing: CoreBluetooth
delivers `peripheralManagerDidUpdateState`, and `IosBlePeripheralServer` already drops its
clients and re-publishes on it. Android gives a GATT server no such callback, so the receiver
*is* that callback.

1. A `BluetoothAdapter.ACTION_STATE_CHANGED` receiver, registered for the server's whole life
   rather than only while advertising -- the off event is the one we were missing.
2. On off: release the advertiser and GATT server, drop every client through the core, and
   report `ServerState.Error` with "Bluetooth is not powered on". Both `TURNING_OFF` and `OFF`
   arrive, so the handler acts only while something of ours is still on the radio.
3. On on: re-publish and re-advertise, but only if `shouldAdvertise` -- a flag recording what
   the user last asked for, so a server they stopped stays stopped.
4. `releaseRadio()` guards every radio call with `runCatching`, for the `DeadObjectException`
   above.

**Verified on two phones (2026-12-03).** Pixel 7a server, Pixel 2 client, radio cycled on the
server with the app untouched:

```
11:29:24  Bluetooth turned off; releasing the server
11:30:06  Bluetooth turned on; restarting the server
11:30:06  Advertising started successfully
11:30:07  onConnectionStateChange ... newState=2
```

The server screen showed `Error` / "Bluetooth is not powered on" with an empty client list
while the radio was off -- where before it claimed "Advertising" and one connected client --
and returned to Advertising by itself. The **client recovered unaided** too: its
`reconnect attempt 2` was still in flight when the server came back, and it connected at
`frame size 514` one second later.

**Still open.** The client gives up after five reconnect attempts (~2 min). The 42-second
outage above fitted inside that budget; a longer one leaves the client needing a manual
reconnect even once the server is healthy. Making the adapter signal available to the central
too -- stop retrying while the radio is off, start again when it returns -- is the follow-up.


### 18. A fast reconnect can frame the whole link at the 23-byte default — FIXED AND VERIFIED (2026-12-03)

**Found 2026-12-02**, during the rapid disconnect/reconnect cycles for #16. One reconnect in
four came up with `connected to …, frame size 20` instead of 514, and stayed that way for
that link's whole life: nothing re-reads the MTU after `onConnected`.

**Evidence.** The negotiation itself *succeeded*; our read of the result raced it.

```
19:20:42.650  configureMTU() - mtu: 517
19:20:42.731  onConfigureMTU() - mtu=517 status=0     ← success
19:20:42.732  connected to …, frame size 20           ← 1 ms later, we use 23 - 3
```

Healthy connections have ~10 ms between the callback and our read; this one had 1 ms.

**Root cause.** In the pinned kable (`kable-core/src/androidMain/kotlin/gatt/Callback.kt`),
`onMtuChanged` sends the event to the channel *before* storing it:

```kotlin
onMtuChanged.trySendOrLog(event)                    // (1) unblocks requestMtu()
if (status == GATT_SUCCESS) this.mtu.value = mtu    // (2) updates the state we then read
```

`Connection.requestMtu` awaits that channel, and `maximumWriteValueLengthForType` reads
`mtu.value ?: DEFAULT_ATT_MTU`. When the coroutine resumed by (1) wins the race against the
binder thread reaching (2), we read `null` and fall back to 20 usable bytes.

**Fix (2026-12-03), no kable change needed.** `AndroidPeripheral.requestMtu` *returns* the
negotiated MTU, taken from the event itself, so that return value cannot race.
`Peripheral.requestLargeMtu()` now returns `Int?` — the Android actual returns what
`requestMtu` agreed, iOS returns null because CoreBluetooth negotiates on its own — and
`frameSizeFrom(negotiatedMtu, reportedMax)` takes the **larger** of the two sources. Both are
lower bounds that can only be wrong by being too small, which is exactly what the race did,
so the larger one is right and the ATT default is the floor.

The decision was pulled into that pure function on purpose: the bug lived in a 1 ms window
against a binder thread and could not be tested where it was. `MtuNegotiationTest` covers it
in six cases, including the race itself (`negotiatedMtu = 517` while the report still says
`20` → 514), iOS's null, a peer negotiating downwards, and an MTU at or below the ATT header.

**Verified on two phones (2026-12-03).** 22 connects over rapid disconnect/reconnect cycles,
**every one at `frame size 514`, none at 20**. At the previously observed rate of about one in
four, five failures would have been expected. The same run exercised two of #16's defensive
paths under stress — `connect attempt 1 failed: Disconnect requested` (Disconnect tapped
mid-connect) and `disconnect ... timed out; releasing it anyway`, which then connected at 514
— and produced no zombie in any of the 22 cycles.

### 19. On the server phone, a Chats row opens the wrong chat screen — FIXED AND VERIFIED (2026-12-03)

**Found 2026-12-03**, while verifying #18.

**What was seen.** On the *server* phone, a message typed into a conversation opened from the
**Chats** list is stored `Queued` and never sends. It cannot: the client-role `ChatViewModel`
owns that screen, and the server phone has no central link to that peer and never will, so
its outbox has nothing to drain into. On the client side the same `Queued` state is harmless
— it drains on the next connect — which makes the server-side version easy to misread.

`ServerChatViewModel` has no `Queued` path at all (`Sending` → `Sent`/`Failed`), so **a
`Queued` message on the server phone is always this wrong-door symptom**.

**Root cause.** The role is *inferred from live connection state*, not recorded:

```kotlin
fun isServerSide(conversation: Conversation): Boolean =
    conversation.peerTransportId != null &&
        conversation.peerTransportId in connectedClientTransportIds
```

If the client is not in the server's list at the instant of the tap — between reconnects, or
before it has connected — the row falls through to `chat/{id}` instead of
`server/chat/{transportId}`. `App.kt`'s comment anticipates the consequence exactly ("opening
the client screen here would render the history correctly and then fail every reply"); what it
does not anticipate is the list being momentarily empty.

`Conversation` carries only `peerTransportId` ("where this peer was last reachable") and
`ConversationEntity` stores `conversationId`, `isPinned`, `isMuted`, `isArchived`. **There is
no role column**, although `CLAUDE.md`'s C2 line claims "a conversation records which BLE role
owns it".

**Fix (2026-12-03): record the role instead of guessing it.** `IncomingMessageCoordinator`
already carried `Role.SERVER` / `Role.CLIENT` for every inbound packet, so it now passes that
to `PeerDirectory.remember`, which stores it on the contact as `lastReachedAsServer` — a
sibling of `lastTransportId`, the two together saying *where* and *how* a peer was last
reached. Both sides announce themselves as soon as a connection comes up, so this is recorded
on every connection, not only when a text arrives. `isServerSide` reads it, keeping the live
client list only as the fallback for a peer we have never completed a connection with:

```kotlin
fun isServerSide(conversation: Conversation): Boolean {
    val transportId = conversation.peerTransportId ?: return false
    return conversation.peerReachedAsServer ?: (transportId in connectedClientTransportIds)
}
```

It went on `contacts` rather than `conversations` deliberately: that table is documented as
holding only the flags the user sets, and its rows are created lazily, so a role column there
would be missing for exactly the conversations that need it. Schema 9, no migration, per the
policy on `ChatDatabase` — installing it wipes both phones.

**Also fixed, because the fix would otherwise lie.** `ServerChatViewModel` hardcoded
`isConnected = true`. Now that this screen correctly opens for an absent client, that dot would
have read "connected" with nothing connected, so it now reads the live client list. A send to
an absent client then becomes `Failed` through `sendTo`'s existing throw — honest — rather than
the client screen's `Queued`, which here is a promise nothing can keep.

**Verified on two phones (2026-12-03).** With the client disconnected, the 7a's Chats row
opened the server chat and a message recorded `Failed`; after reconnecting, the next one was
delivered. The database confirms it: `contacts.lastReachedAsServer = 1`, outbound `sm1` = Read,
`sm2` (client away) = **Failed**, `sm2a` (reconnected) = Read, and `pending_messages` **empty** —
nothing was queued on the server phone at any point. 152 unit tests pass, 7 of them new:
three in `IncomingMessageCoordinatorTest` for the role actually recorded per transport
(including a peer that swaps sides), three in `ConversationsViewModelTest` for routing while
away, routing when both roles are live, and the no-role fallback, and two for the indicator.

## Re-test on two phones: the robustness batch — DONE 2026-12-04

**Devices:** Pixel 7a (Android 17, server role) · Pixel 2 (Android 11, client role).
**Build:** `dev` at `289b4e4`, debug APK installed on both phones.
Covers the robustness batch (`427317b`, follow-ups `d683dba`) and the UI/theme/a11y batch
(`28db8a4`…`7ee8b15`), neither of which had ever run on a phone. **All boxes pass.** Two new
defects (#20, #21) and one nit were found alongside, none of them blocking.

The UI batch is visibly live: dark scheme, Material icons instead of emoji, and the server
state reads "Running: others can find you". Schema stayed at v8, so the Dec 3 history
survived the install.

**Regression check (confirms nothing verified on 2026-12-03 broke):**

- [x] Server Mode on the 7a; the ongoing notification appears. Verified in the system, not
      only on screen: `BluechatService` `isForeground=true`, `types=0x10` (`connectedDevice`),
      notification "Bluechat is active / Discoverable, waiting for others" on channel
      `bluechat_session`. The new Android 14+ permission guard does not get in the way when
      permissions are granted.
- [x] Connect from the Pixel 2, one message each way, both reached **Read**.
      `connected to E8:D5:2B:72:7C:5A, frame size 514` — #18 holds on a fresh link, and the
      connect went through the #16 close-previous-link path.
- [x] Long multi-frame message server→client over the changed send path (#15). A 1499-character
      message arrived **byte-identical**: sha256 `9623441896e5ef3a`, length 1499 on both
      phones. Note a message must exceed ~450 characters to span frames at a 514-byte MTU; a
      280-character "long" message fits in one frame and proves nothing about reassembly.
- [x] Group message with the client connected: **Sent** → **Read**, arrives. On the client it
      lands in the 1:1 thread with the host, as designed today (the gap M4 closes).

**The new behaviour:**

- [x] **Group message to nobody:** `r1-group-nobody` → **`Failed`** in the database, while
      `r1-group-ok` sent moments earlier is `Read`. A group send that reached no one no longer
      reports Sent.
- [x] **Error banner, server:** "Bluetooth is off. Turn it on to keep the server running."
      appears on the chat list, and clears by itself once the radio is back. #17's recovery is
      real, not cosmetic: logcat shows the service restarted from the app's own adapter
      receiver — `Background started FGS: Allowed [... tempAllowListReason:
      android.bluetooth.adapter.action.STATE_CHANGED, reasonCode:BLUETOOTH_BROADCAST]` — and
      `isForeground=true` afterwards.
- [x] **Error banner, client — and #16's 5 s write deadline, verified on hardware for the
      first time.** Banner reads "The connection stopped responding. Reconnecting…", with the
      "Reconnecting… (attempt 1 of 5)" bar above it. It cleared by itself on reconnect, at
      `frame size 514`. See "Provoking an unacknowledged write" below for the method — turning
      the server's Bluetooth off does **not** test this (see the same note).
- [x] **Dismiss:** a dismissed banner stays away. It stays away *too* well — see **#20**.
- [x] **Scan messages:** Bluetooth off on the 7a → "Bluetooth is off. Turn it on to find people
      nearby." with `scan failed: UnmetRequirementException: Bluetooth was STATE_OFF, but
      STATE_ON was required` in `Bluechat/Central`. Location off on the Pixel 2 → "Location is
      off. This Android version needs it to scan for Bluetooth devices." with `scan failed:
      UnmetRequirementException: Location services are required for scanning but are disabled`.
      Both name the actual cause. Two caveats: the error only appears once **Start Scan** is
      pressed (entering the picker alone shows the ordinary empty state), and the banner does
      not clear when the cause is fixed — see **#21**.
- [x] **Android 14+ without permission:** no crash, app stays up, **no service record at all**.
      The expected `SessionServiceLauncher: No Bluetooth permission` line does **not** appear,
      and should not: `launchService()` only runs when the session flow goes active, and
      without the permission the server never starts advertising, so the session never goes
      active. The server screen says "Bluetooth permission missing". The crash is prevented one
      layer earlier than the guard; the guard remains the backstop for a live session without
      the permission. Revoke/grant over adb (`pm revoke com.bluechat
      android.permission.BLUETOOTH_{CONNECT,SCAN,ADVERTISE}`) is quicker than the settings UI;
      denying the dialog sets `USER_FIXED`, so after re-granting the app asks for nothing on
      next launch.
- [x] **Demo mode** still shows under Settings → Developer in a debug build (`isDebugBuild`).

**iOS, with F2** (no Apple hardware yet): Bluetooth off / not allowed in Settings each show
their own message and no error flashes at start-up; Stop Server, then Bluetooth off and on,
must leave the server stopped; Start, Stop, Start again must not publish the service twice.

### Defect #20 — a dismissed banner is suppressed for good

**Where:** `ConversationsViewModel`, the chat list's error banner.

**Symptom:** dismiss "Bluetooth is off. Turn it on to keep the server running.", turn Bluetooth
on (the server recovers, the error clears), then turn Bluetooth off again — **no banner**. The
same message can never be shown again for the life of the ViewModel.

**Root cause:** `dismissedError` holds the dismissed *text* and is never reset when
`currentError` goes null:

```kotlin
private val dismissedError = MutableStateFlow<String?>(null)
private val error = combine(currentError, dismissedError) { current, dismissed ->
    current?.takeIf { it != dismissed }
}
fun dismissError() { dismissedError.value = currentError.first() }
```

A dismissal is meant to silence the problem in front of you, not every future recurrence of it.
"Bluetooth is off" is exactly the error a user dismisses once and needs to see again.

**Fix (not applied):** clear `dismissedError` when `currentError` becomes null, so a dismissal
lapses as soon as the problem goes away. A ViewModel test covers it.

**Fix (2026-12-04, same day):** `ConversationsViewModel` resets `dismissedError` as soon as
`currentError` goes null, so a dismissal lapses with the problem it silenced. The comparison
stays by text, which is what lets a *different* error through while the dismissed one is still
current. Two tests: a dismissal lapses after a recovery, and it still holds while its error is
current.

**Status:** FIXED AND VERIFIED on two phones, 2026-12-04. Dismiss "Bluetooth is off", turn the
radio on, turn it off again — the banner comes back.

### Defect #21 — a scan error stays on screen after its cause is fixed

**Where:** `DeviceViewModel` / `KableCentralController`, the New chat picker.

**Symptom:** scan with Location off on the Pixel 2 → the correct banner appears. Turn Location
back **on** and the banner stays, with nothing to suggest the app has noticed.

**Root cause:** the same family as #20 — nothing clears an error when its cause goes away.
`_lastError` is only reset by `clearError()`, which `startScan()` and `connectToDevice()` call,
and the picker keeps the last value it saw:

```kotlin
errorMessage = error ?: state.errorMessage      // sticky once set
```

Nothing observes the adapter or Location state, so fixing the cause cannot clear the banner;
only pressing **Start Scan** again does.

**Fix (2026-12-04, same day):** the scan now retries while somebody holds it — retrying is what
notices the cause is fixed, since nothing watches those switches. Three things make it safe:

- **10 s between attempts**, deliberately well clear of Android's five-scans-in-30-seconds
  throttle. A tighter loop would get the app silently degraded to an opportunistic scan, which
  is this same defect with no message at all.
- **The error clears only once an attempt has survived 1.5 s.** An unmet requirement throws
  almost at once, so clearing before an attempt would blink the banner off and on at every
  retry, and clearing on the first advertisement would leave it up in a room with nobody else
  in it.
- **The clear-on-success job is a child of the attempt**, so a cancelled scan takes it with it
  rather than clearing an error that belongs to a scan already gone.

`scanControl` became injectable to make this testable: the scan path ran on a real
`Dispatchers.Default.limitedParallelism(1)`, which virtual time cannot drive, which is why
there were no scan tests at all. Tests pass the test scheduler; the default is unchanged.

**Not covered by a test:** that releasing the hold stops the retrying. The behaviour is right
(the retry loop lives inside `scanJob`, and cancellation propagates through it), but asserting
it needs the hold's 2 s grace interleaved with the real-dispatcher path, and a test that passes
for the wrong reason is worse than none.

**Status:** FIXED AND VERIFIED on two phones, 2026-12-04. Scan with Location off, turn Location
on, wait — the banner clears by itself within ~12 s.

### Nit — a failed scan still presents as a running one

On the Bluetooth-off path the picker shows the red error **and** "Looking for people nearby…"
with the progress bar running and the button on "Stop Scan". The Location-off path on the
Pixel 2 stops the scan properly ("Start Scan", "Nobody found yet"), so this is specific to the
Bluetooth-off branch. Cosmetic.

### Observation — the 5 s deadline can report a false Failed

`r1-deadline-3` is **`Failed`** on the Pixel 2 but **present on the 7a**, same `messageUuid`,
in both the 1:1 and `broadcast` threads. The write was delivered; only the acknowledgement did
not come back within the deadline. The sender tells the user it failed while the recipient
already has the message.

Not caused by this batch — it is inherent to #16's deadline, and the safe direction to err in.
It matters for the deferred **D2 tap-to-retry**: retrying such a message would send a second
copy, so retry needs receiver-side de-duplication on `messageUuid` to be safe.

### Provoking an unacknowledged write (method worth keeping)

Switching the server's Bluetooth off does **not** exercise the 5 s write deadline. The stack
reports a prompt disconnect (`link ... dropped: Unknown(status=21)`), so the write fails fast
and the deadline never fires. That is why this stayed untested on hardware through the
2026-12-03 run.

What works, reproducibly: **freeze the server's app process while leaving the link up.** The
Bluetooth stack runs in its own process, but the app must call `sendResponse` for a write with
`responseNeeded`, so a frozen app leaves the central's write unanswered with the connection
still established:

```bash
adb -s <server> shell run-as com.bluechat kill -STOP $(adb -s <server> shell pidof com.bluechat)
# send a message from the client — the banner appears after ~5 s
adb -s <server> shell run-as com.bluechat kill -CONT <pid>
```

(Plain `kill` is "Operation not permitted"; it has to go through `run-as`.) The tell in the log
is a drop with no status from the stack:

```
Bluechat/Central: write to E8:D5:2B:72:7C:5A was not acknowledged; dropping the link
Bluechat/Central: link to E8:D5:2B:72:7C:5A dropped: null
Bluechat/Central: reconnect attempt 1 to E8:D5:2B:72:7C:5A
```

`dropped: null` means we dropped it ourselves; `dropped: Unknown(status=21)` means the stack did.

## Connect from a disconnected client chat (2026-12-04)

Built and device-verified the same day. A disconnected client chat used to offer only
"Disconnect" — a no-op on a dead link — and anything typed sat in the outbox until the user
reconnected from another screen. The top bar now follows the connection state (Disconnect
only while there is a link of ours to drop, otherwise a back arrow, which on iOS is the only
way back), and an `OfflineNotice` between the messages and the composer names what is waiting
and offers **Connect**.

Connect re-arms the auto-reconnect — it gives up after five attempts and stays given up, which
is the carried-forward half of #17 — and holds the scan until the peer advertises (up to 12 s)
before dialling.

**Two defects found while verifying it on the phones, both fixed:**

- **Connect dialled a peer id, not an address.** The chat route carries the *conversation* id,
  which is the peer's stable id as soon as one is known and an address only when the chat was
  opened straight from the picker. `BleController.connect` looks the argument up in a cache
  keyed by transport address, so it matched nothing and every attempt failed with "Device is
  no longer in range. Scan again." It now resolves the address from the contact
  (`lastTransportId`), falling back to the route argument for a peer we have never exchanged
  profiles with. The log prints the address it dials.
- **Nothing retired the error when the link came up** — the third sighting of #20/#21's root in
  one day. A stale "Device is no longer in range" sat in the picker while the chat behind it
  was connected. `_lastError` is now cleared when a link reaches `Connected`, and the picker
  drops its sticky copy while connected (it keeps it otherwise, because a dead scan still has
  to be distinguishable from "nobody nearby"). This is more evidence for the whole-pass rethink
  in the roadmap's Deferred table.

A fixed 2 s window before connecting was also wrong, though it was not the cause: the
advertisement cache is in memory, so it is empty after every app start, and the auto-reconnect
only gets away with 2 s because it takes five of them.

**Verified on two phones:** Disconnect from the chat, re-enter from the chat list, Connect —
three cycles, each `connected to E8:D5:2B:72:7C:5A, frame size 514` within two seconds, and a
message queued while disconnected drains without leaving the screen.

**Not verified:** the iOS UI tests (`DemoModeUITests` taps "Disconnect" at three places) — no
Xcode on this machine. They should pass, since each of those follows a connect, but run them on
a Mac before trusting it.

## Environmental notes from the 2026-12-03 and 2026-12-04 runs — not app bugs

- **The picker shows a stale cached name.** The server's row reads `Bluechat`, the adapter
  name from pre-B4 builds, not `Pixel 7a`. The advertisement carries no name (the 128-bit
  UUID fills the budget) and the scan response's name was not coming through, so
  `advertisement.peripheralName ?: advertisement.name` falls back to the OS's cached name for
  that address. It cost most of a test session: a row that looks like stale history is in fact
  the live server. **Addressed in code by M1 (2026-12-04)**: the server advertises its display
  name as service data under our own UUID and the scanner prefers that over the cache. Not yet
  seen on a phone — that is the first thing the next two-phone run checks.
- **Android throttles repeated scans silently.** Starting more than five scans in 30 seconds
  makes Android degrade the app's scan to opportunistic: no error, no results.
  `setScanHold`'s grace period exists for this, but a tester tapping in and out of the picker
  defeats it. When a scan finds nothing, leave the picker open and untouched for 30 s before
  concluding anything.
- **`svc bluetooth disable` does not work over adb** on Android 11 (`SecurityException: Need
  BLUETOOTH ADMIN permission`). Toggle the radio by hand.
- **`sqlite3` is not on the Pixel 2.** Pull the database instead: `run-as com.bluechat cat
  /data/data/com.bluechat/databases/bluechat.db` (and `.db-wal`, where the recent rows are)
  and read it on the host.
- **"Bluetooth off" can still be `BLE_ON`.** With the radio off from the user's point of view
  (`settings get global bluetooth_on` = 0) the adapter can report `BLE_ON`, because Android's
  "Bluetooth scanning" location feature keeps the LE stack alive. Check the app's own log for
  the scan result rather than assuming the radio state from the quick-settings tile.
- **The picker only fails once a scan is started.** Entering New chat with Bluetooth off shows
  the ordinary "Nobody found yet" empty state; the error arrives after **Start Scan**. Do not
  read the empty state as a missing error message.
- **`adb shell input text` silently drops trailing characters** on long strings. Check the
  sender's own database row, not the text you meant to type, before calling a message truncated.
- **A received message appears twice on the server.** Same `messageUuid`, once in the 1:1
  thread and once in `broadcast`: the documented server-role mirroring (C2), not a duplicate.
- **The 7a dropped off USB mid-session.** `adb` then blocks on "waiting for device" rather than
  failing; re-seat the cable and re-run.

## Pending test on two phones: M1 (advertised name) — and M2 if installed from its branch

**Devices:** Pixel 7a and Pixel 2. **Build:** `dev` at `f3148fa` or later tests M1 alone.
`m2-conversation-ids` tests M1 and M2 together.
- **The database is wiped on install** (schema 10 on `dev`, 11 on the M2 branch). Every
  device is then one the other has never met, which is the case the name exists for.
- **Before starting:** set distinct display names (Settings), e.g. "Anna" on the 7a and "Ben"
  on the Pixel 2. The default "Bluechat" would make the name indistinguishable from the old
  fallbacks.

**M1: the name before connecting.** Nothing on a computer can check this part.

- [ ] 7a runs Server Mode ("Advertising", no error). On the Pixel 2, New chat → Start Scan
      shows the 7a as **Anna**, not "Pixel 7a", not "Bluechat", not a MAC address. Leave the
      picker 30 s before calling it missing (scan throttling).
- [ ] Roles swapped: the Pixel 2's server shows up as **Ben** on the 7a.
- [ ] Long name "Alexandra Sophie" shows as **Alexandra So** (12 bytes). After connecting, the
      chat title and the contact show the full name.
- [ ] Accented name "Jürgen Schmidt" shows as **Jürgen Schm**, with the "ü" intact.
- [ ] Rename in Settings while advertising: the other phone's picker shows the new name within
      a few seconds, and the server still says "Advertising".
- [ ] Nothing else broke: connect, one message each way, both reach **Read**. Disconnect and
      reconnect from the chat's "Connect".
- If the name is missing but advertising works, look for
  `Advertisement too large with the name; retrying without it` in
  `adb logcat -s BlePeripheralServer`. The scan response is exactly 31 bytes, and a stack
  that counts differently falls back to no name.
- Optional, the stored protocol: pull `bluechat.db` (plus `-wal`, `-shm`) as described above
  and check `SELECT announcedName, protocolVersion, capabilities FROM contacts;`. The other
  phone should show `1` and an empty string.

**M2 (branch only): direct chats must be unchanged.** M2 adds no UI, so the whole check is
that nothing a user does looks or behaves differently.

- [ ] Direct chat both ways, a multi-frame message (> 450 characters) included: arrives whole,
      **Read** on both sides.
- [ ] Chat list: one row per person, the right preview, unread count and presence. Pin, mute,
      archive and delete work as before.
- [ ] Server's Group Chat: a group message reaches the client, and the client's messages show
      in the host's Group Chat (the mirror).
- [ ] Notification tap opens the right chat, in both roles.
- Topics cannot be created on a phone yet (M4). They are covered by the e2e and unit tests.

**M3 (branch `m3-identity-keys`, includes M1 and M2): who is on the other end.** Schema 12,
so the database is wiped again; each phone also makes its key on first launch.

- [ ] Connect both ways as above. Contacts → the other person → menu → **Compare keys**: the
      phones show the same two keys, swapped ("Their key" on one is "Your key" on the other).
- [ ] No contact reads "Unverified" while both phones run this build.
- [ ] Every M1/M2 check above still passes; the handshake must not cost a message. Send the
      first message **immediately** after "Connected", in both roles: it must arrive, not fail.
- [ ] Time a connect (tap to "Connected" and first message through) against the M2 build. The
      handshake adds one round trip; note it if it is noticeable.
- [ ] Reinstall the app on one phone (`adb uninstall`, then install): it gets a new key and the
      other phone sees a **new** contact, not the old one. The old contact is not reused.
- [ ] Optional, an old build: one phone on `dev` (before M3). They still chat both ways; on
      the M3 phone that contact reads **Unverified**, and Compare keys says so.
- In `adb logcat -s Bluechat/Server Bluechat/Central`, a line `refused from …` means a gate
  dropped something. During a normal session there should be none.

**After M3, same branch (`m3-identity-keys` at `a00d1e6` or later).** Schema still 12. All of
it is unit-, e2e- and simulator-tested; none of it has run over a radio.

*M3 follow-ups:*
- [ ] Settings → **Your key** shows the same fingerprint as "Your key" in Compare keys.
- [ ] The chat's top bar shows **Encrypted** with a lock beside the connection status, in both
      roles.
- [ ] Rename one phone to the other's name, reconnect: the newer contact reads "You already
      have a contact named …" in Contacts; renaming either clears it.

*Bluetooth error pass (both roles):*
- [ ] Radio off on the server: it shows **Waiting for Bluetooth**, the chat list banner says
      "Bluetooth is off. Turn it on to chat with people nearby.", the session notification
      stays. Radio back on: it advertises again by itself, the banner goes by itself (#17
      still holds, now through `BluetoothRadio`).
- [ ] Radio off on the client during a chat: "Reconnecting…" waits without counting attempts
      (leave it off a minute). Radio on: it reconnects without a tap.
- [ ] Revoke Bluetooth permission (Android settings) and reopen: the banner says Bluechat is not
      allowed to use Bluetooth.

*F1, encryption:*
- [ ] Everything above passes with the link sealed; no `refused from …` in logcat during a
      normal session. The first message right after "Connected" still arrives, both roles:
      sends now wait for **both** profiles.
- [ ] Time a connect against the M3 build: F1 adds no round trip, but the Hello and profile
      grow (an X25519 key, a v2 signature). At the 23-byte default MTU the handshake must still
      finish well inside 5 s — try a connect right after Bluetooth on, before the MTU is raised.
- [ ] Long message (> 450 characters) both ways arrives byte-identical: a sealed box is about
      a third larger in base64, so it spans more frames than before.
- [ ] Optional, an M3 build (`ea6f947`) on one phone: they chat both ways, and the F1 phone's
      top bar reads **Verified, not encrypted** (D8).

*D9, the `conversations` capability (2026-12-26):*
- [ ] Both phones on this build: a topic opened from one side is answered from the other and
      stays out of the direct chat. This is the first run where it can work at all -- until D9
      the capability was not announced, so a peer had no way to know the topic would be filed.
- [ ] With an M3 build (`ea6f947`) on one phone, the newer phone offers no topic with it and
      sends none: nothing of a topic may appear in that phone's direct chat. There is no
      topic-creation UI before M4, so this is reachable only from a debug build or a test.
- Logcat `refused from …: sealed envelope: replayed or too old` or `… does not open` during a
  normal session would be a bug: note what preceded it.

*E4, Reply from a notification:*
- [ ] Android, both roles: a message arrives with the app in the background; **Reply** in the
      notification sends it. The reply shows in the notification as "You", arrives on the
      other phone, and the chat shows it **Sent**, then **Read** once opened over there.
- [ ] Reply with the link down (client role: disconnect first): the notification says
      "(sends when connected)"; opening that chat once connected sends it.
- [ ] Server role, client gone: "(not sent: open the chat to try again)"; the chat shows Failed.
- [ ] Reply to the server's **Group Chat** notification reaches the client.
- [ ] Swipe the app away (process killed, service stopped), then reply from a notification
      still showing: no crash; the reply is stored and marked queued or not sent.

*iOS only (needs an iPhone; listed so it is not forgotten):*
- [ ] Reply from a notification, in the foreground and with the app in the background.
- [ ] Server state restoration: iPhone as server, app terminated by the system (not swiped away,
      which ends restoration), a message from the client relaunches it and arrives; the
      reply goes back sealed (keys from the Keychain).
- [ ] The app icon badge shows the total unread and clears as chats are read.

---

## Device session 2026-12-26 — Pixel 7a (Android 17) and Pixel 2 (Android 11), branch `m3-identity-keys`

First run of this branch on a radio. M1 passed in both directions; one serious defect found
and fixed; two environmental notes.

### Defect #22 — every message over ~125 characters failed to send

**Where:** `frameSizeFrom` (`data/ble/MtuNegotiation.kt`), so both roles and both platforms.

**Symptom:** on a healthy, sealed, connected link, a message of 130 characters or more was
marked `Failed` and **nothing at all** reached the peer — not even its first frame. Messages
up to 120 characters went through and were marked `Read`. Nothing in logcat said why.

**Root cause:** `frameSizeFrom` returned `max(MTU - 3, reportedMax)` with no upper bound. At
the 517 we negotiate that is **514**, but the Bluetooth Core spec caps an attribute value at
**512 octets**, so a full-size frame is two bytes too long and the stack rejects the write.
Only a message long enough to need a *second* frame ever fills a frame completely, which is
why short messages were fine and longer ones failed outright. The write *threw* rather than
timing out, so `onLinkUnresponsive` never ran, the link stayed up and kept polling RSSI, and
the chat went on working for short messages.

**Not an F1 regression.** 514 has always been wrong. F1's base64 expansion (about a third,
plus the `Sealed` wrapper) moved the one-frame limit down from roughly 400 characters to
about 125, which is what made a latent bug reachable in ordinary use.

**Why it was invisible:** `MessageSender.record()` caught with `catch (_: Exception)` and
logged nothing, against the standing rule not to swallow errors on BLE flows. It now logs the
exception class and message under `Bluechat/Send`; the chat still shows only "Failed".

**Fix:** cap at `MAX_ATT_VALUE_SIZE` (512) in `frameSizeFrom`, and log the swallowed
exception. `MtuNegotiationTest` gains a case asserting no MTU can produce a frame over the
limit.

**Re-verified** on the two phones the same day. Before: 8, 16, 100, 120 `Read`; 130, 140, 148,
300, 499 `Failed`, with zero `onCharacteristicWriteRequest` at the server. After: the log
reads `frame size 512`, and 130, 300 and 499 are all `Sent` and byte-identical in both
phones' databases (SHA-256 compared, not eyeballed).

### Defect #22, the server half — and it reported the lost messages as Sent

Fixing `frameSizeFrom` fixed only the central. The Android server computes its own size,
`(clientMtu[address] ?: DEFAULT_ATT_MTU) - ATT_HEADER_SIZE`, which never went through
`frameSizeFrom` and so was still 514. Server→client messages of 130, 300 and 499 characters
were therefore lost — **and marked `Sent`**, which is worse than the central's behaviour: an
oversized write *throws*, so the user at least saw `Failed`, while on Android 11 the notify
path reported success for a frame the stack never delivered. The link was healthy throughout
(the client's own long messages were `Read` at the same moment), so this was silent loss of
exactly the kind defect #15 was about.

`sendToAll` shares the same `send()`, so the group thread lost long messages to every client
too.

**Fix:** cap in `PeripheralServerCore.send()`, the one place the core consumes
`transport.maxFrameSize(...)`, rather than in each transport — that covers Android, iOS and
the simulated transport, and a future transport cannot get it wrong. `PeripheralServerCoreTest`
drives the fake transport at 514 and asserts no emitted frame exceeds the limit.

**Re-verified:** 130, 300 and 499 server→client all `Read` and byte-identical by SHA-256, and
a 499-character group broadcast arrives intact.

### Error pass, Bluetooth radio off/on: PASSED, both roles

| case | result |
|---|---|
| server's radio off: releases the server, `Waiting for Bluetooth`, chat-list banner, session notification stays | pass (`09:28:22 Bluetooth turned off; releasing the server`) |
| server's radio on: re-advertises unprompted, banner retires itself, no taps | pass, 52 ms (`09:31:54.804` → `.856`) |
| client sees the peer vanish while its *own* radio is on: counts five attempts and gives up, then offers Connect | pass -- "Lost the connection and could not get it back." |
| client's own radio off: waits **without** spending attempts | pass -- `waiting for Bluetooth to reconnect`, 61 s, 0 attempts |
| client's radio on: reconnects with no tap | pass -- attempt 1 at `09:37:03.749`, connected `.495`, handshake and MTU 517 |

Defect #17's fix holds now that the watching sits in `BluetoothRadio` rather than the server's
own receiver, and the radio's message is derived rather than latched, so it went by itself.

### E4 notification replies: the main case passes, the queued case does not

**Passes:** a message arriving with the app in the background posts a `MessagingStyle`
notification per conversation (tag = peer id, one Reply action). The inline reply sends,
appears in the notification under **You**, arrives on the peer, and is marked `Read` once the
peer has the chat open. A reply while genuinely disconnected is stored `Queued` and the
notification says **"(sends when connected)"** -- the right wording and the right branch.
The outbox is **persisted** (`pending_messages`), so a queued reply survives a process death.

**Fixed, and re-verified on the phones: a queued reply never sent, over a healthy sealed link.** `QUEUED-REPLY-E4` sat at
`Failed` with the row still in the outbox (retryCount 2) while the chat showed
`Connected · Signal good · Encrypted`. Three separate causes, two identified:

1. **The drain was handed the wrong key when the chat was opened from the picker.**
   `peerKey` "starts as the transport address and switches to the peer id once it is
   announced", and `sendQueuedMessages()` took `conversationKey.first()` -- the address at
   that instant -- while the outbox rows are keyed on the peer id. It drained nothing, and
   `distinctUntilChanged()` on the connection state guaranteed no second try, because the
   link never transitions again. Reopening the chat from the chat list *did* fire a drain with
   the right key, which confirmed it. **Fix:** drain on the *pair* -- `combine` of the
   connection state and `conversationKey` -- so the resolving key fires a second drain. A
   `ChatViewModelTest` case holds it: without the fix it fails with
   `expected:<[queued from the notification]> but was:<[]>`, the device symptom exactly.
   Re-verified on the phones: the message stuck at `Failed` with retryCount 2 went out as
   `Sent` and the outbox row was removed.
2. **`drainOutbox` swallowed its exception** (`catch (_: Exception)`) -- the same trap as
   defect #22, in a second place. Now logged. The throw did not come back once the key fix
   was in and the link was clean, so it was the chat screen's own reconnect churn
   (`09:55:01 closing the previous link ... first`), not a separate defect.
3. **Partly explained:** after a reinstall the chat opened from the chat list is titled `Chat`
   with no peer name, does not auto-connect, and its **Connect button logged nothing at all** --
   that last part was the app crashing (defect #24). The missing name and the `Encrypted` badge
   showing while `Not connected` are still open.

### M3 -- the key fingerprints: PASSED, checked against an independent computation

`Contacts -> <peer> -> Compare keys` on both phones, with the expected values computed
separately from the stored peer ids (`base64url -> 32 raw bytes -> SHA-256 -> first 10 bytes ->
five groups of four hex`):

| | Their key | Your key |
|---|---|---|
| Pixel 7a | `B5D7 0B73 30B1 F2B4 B65E` | `6AA3 713C AE36 61A6 C9B2` |
| Pixel 2 | `6AA3 713C AE36 61A6 C9B2` | `B5D7 0B73 30B1 F2B4 B65E` |

Both dialogs matched the computed fingerprints exactly and showed the same pair swapped, which
also confirms the peer id is the raw 32-byte Ed25519 public key and that the derivation follows
design §5.4.

**Not yet run: the namesake hint.** "You already have a contact named ..." needs *two* contacts
sharing a display name on one phone (`olderNamesakeOf`), and each phone has exactly one. With
two phones the only way to make a second is to give one of them a new identity -- clear its app
data and keep the display name -- which is the real scenario the design describes, but it wipes
that phone's contacts and history, so it has to come after anything that needs the current pair.

### Group chat with two clients: PASSED -- the first run with more than one

With the Pixel 2 as server and both the Pixel 7a (API 37) and the MediaPad (API 24) connected,
`Connected clients (2)` listing `SevenB` and `Tablet`:

| message | 7a | tablet | server |
|---|---|---|---|
| 45 characters | received | received | `Read` |
| 499 characters | `6edd78c020d5da60` | `6edd78c020d5da60` | `6edd78c020d5da60`, `Read` |

Byte-identical on all three. This is the first time `sendToAll` has run against more than one
client, and the first time the server's 512-byte frame cap (defect #22, server half) has been
exercised against two clients on different stacks at once -- the multi-frame fan-out is what
that defect broke.

The tablet's name reached the server through the profile on connect, which is the graceful
degradation the API 24 note below predicts: unnamed in the picker, correctly named once
connected. Its MTU negotiated to 517 and its frame size to 512, the same as the phones.

Both clients still file a group message under the *server's peer conversation* rather than a
group one, as noted before: groups get real ids in M4.

**Observation, not reproduced:** on its first connection the tablet dropped its own link after
31 seconds (`dropped: null`) and then failed all five reconnects without the server seeing a
single attempt, though the server stayed advertised and the 7a stayed connected to it
throughout. A fresh process reconnected and stayed up. Worth watching for; one occurrence, cause
unknown.

### M1's advertised name does not arrive at all on API 24 (the minSdk floor)

A third device joined the session: a Huawei MediaPad BAH-L09, **Android 7.0, API 24** --
exactly `minSdk`, never tested before. The app installs, starts, resolves its Koin graph and
shows the **two-pane tablet layout** (until now only run on the iPad simulator). Scanning needs
Location, which it says in its own words -- "Location is off. This Android version needs it to
scan for Bluetooth devices." -- and that banner **retired itself** when Location came on.

But its picker lists a Bluechat server as **"Unknown device"** with only an address. Scanning the
same advertiser at the same moment:

| scanner | API | shows |
|---|---|---|
| Pixel 7a | 37 | `Pixel2` |
| Pixel 2 | 30 | named correctly (earlier in this session) |
| MediaPad | 24 | **`Unknown device`** |

all for `62:62:B3:72:6A:31 · -61 dBm`. The name resolution is
`serviceData(SERVICE_UUID) ?: peripheralName ?: name`, and on API 24 all three are empty: the
Android server sets no local name on purpose (defects #7, #9) and the OS has no cached name for
an address never connected, so everything rests on the service data.

**Likely cause (inference, not verified):** AOSP's `ScanRecord` parser only handles
`DATA_TYPE_SERVICE_DATA_128_BIT` from Android 8 (API 26), so a 128-bit service data field is
silently absent on 24/25. The observed boundary -- 24 fails, 30 and 37 work -- fits.

**There is no workaround inside M1's design.** The name rides in `addServiceData` under our
128-bit UUID, and Android's advertiser offers only `setIncludeDeviceName(true)`, which would
publish the *adapter* name -- the one thing B4 and defects #7/#9 forbid touching. A 16-bit
service data field would need an assigned number, which the `AdvertisedName` KDoc already
rejects for the same reason it rejects manufacturer data.

So it degrades gracefully rather than breaking: an API 24--25 scanner shows the address until it
connects, and the real name arrives in the profile. Worth deciding whether `minSdk` should
become 26, since M1's entire purpose -- knowing who is there *before* connecting -- cannot work
below it.

### Defect #24 -- the chat screen's Connect crashed the app

Found by accident: the 7a's crash buffer held a `FATAL EXCEPTION: main` at `10:00:08`, which is
the moment the earlier note below calls "its Connect button logs nothing at all". Nothing was
logged because **the process died**.

```
com.juul.kable.NotConnectedException: Disconnect detected
    at com.juul.kable.Connection$special$$inlined$on$1.invokeSuspend(Connection.kt:298)
    Suppressed: ... [StandaloneCoroutine{Cancelling}, Dispatchers.Main.immediate]
```

kable throws from its own handler, which runs in *our* coroutine's context -- a
`viewModelScope.launch`, hence `Main.immediate`. `ChatViewModel.connect()` wrapped the attempt
in `try { ... } finally { ... }` with **no `catch`**, so the exception left the `launch` and
reached the default handler. `DeviceViewModel.connectToDevice` has always caught it and reported
through `errorMessage`; the chat screen's path never did -- two call sites, one guarded.

**Fix:** catch it, log it, and show it on the screen, with `CancellationException` rethrown
first so a connect cancelled by the screen closing is still not reported as a failure (the
pattern `MessageSender.record` already uses). The state combine now falls back to the
ViewModel's own error (`error ?: ui.errorMessage`) so a local failure has somewhere to show,
and `connect()` clears it when the next attempt starts, so the error says what retires it.
`ChatViewModelTest` holds it: without the guard the case fails.

Both the crash and the stale-address problem are the same situation -- an in-chat Connect
against an address the peer no longer advertises -- so this is what that path did *in addition*
to not reconnecting.

### Defect #23 -- stopping the server leaves its clients believing they are connected

`stopAdvertising()` calls `releaseRadio()`, which does `gattServer?.close()`. There is no
`cancelConnection()` anywhere in `AndroidBlePeripheralServer`, and on Android `close()` only
releases this process's handle: it does not disconnect connected clients. The ACL link
therefore survives with the service gone. The client went on showing
`Connected · Signal excellent · Encrypted` for minutes (RSSI polling still succeeding), its
server list emptied, and the first send failed with
`NoSuchElementException: Service 1706bbc0-... not found` -- visible only because of the
`record` logging added for #22. **Fix:** cancel each client's connection before closing the
server, so the client sees a real disconnect and its reconnect engages. Not yet done.

### Observation -- the picker serves stale scan entries, and that defeats the auto-reconnect

After a radio cycle the Pixel 2 advertised a new address every time. The central's reconnect
retries the *remembered* address, so all five attempts failed while the peer was advertising
healthily a few feet away; only a fresh scan recovered it. Worse, the picker listed the dead
address `67:C4:F9:2D:CE:0C` at **-56 dBm** two minutes after it had stopped being used, so the
entry looked live and a connect to it burned the full 30 s timeout. M1 already puts a stable
name in the scan response, so the peer is identifiable without its address; neither the
reconnect nor the in-chat Connect uses it. Same staleness as the rename observation above.

### M1 — the advertised name: PASSED, both directions

- Pixel 7a as server, Pixel 2 scanning: the picker showed `SevenA` on a phone that had never
  connected to it. The 7a's *adapter* name is "Pixel 7a", so the name can only have come from
  our service data.
- Pixel 2 (API 30) as server, 7a scanning: showed `Pixel2`.
- **Advertising started on the first attempt on both**, so the 31-byte budget holds with a
  12-byte name. The no-name retry path was therefore never exercised and remains untested.
- **A rename while advertising re-advertises at once** — within 40 ms of each edit.

### Observation — a running scan does not notice a peer's rename

A scan already in progress kept showing the old name for over two minutes after the peer
re-advertised; a fresh scan showed the new one immediately. Not the five-scans-per-30-seconds
throttle (only five registrations all session, none clustered) and no `SCAN_FAILED`. Most
likely the stack caching a device's scan response for the life of a scan session, since the
name travels in the scan response rather than the advertisement. Small user impact; the fix,
if wanted, is in the picker.

### Observation — in-chat Connect cannot follow a rotated random address

After reinstalling, the Pixel 2 advertised a new random address. `ChatViewModel.connect()`
waits up to 12 s for the contact's stored `lastTransportId`, never sees it, and reports
"Device is no longer in range"; only **New chat** recovers it. BLE random addresses rotate on
their own, so this is not limited to reinstalls. M1 now puts a stable name in the scan
response and M3 a stable id in the profile, so a reconnect could match on something other
than the address.

### Environmental — the two phones had bonded, and that broke service discovery

The first connection attempt failed with "Could not find the chat service on this device",
after two `GATT_CONN_TIMEOUT`s and a `GATT_ERROR(133)`. Both phones held a bond for each
other (`[Packages]: [com.bluechat]`), created during the attempt. Unpairing on both fixed it
at once. The app does not ask for a bond — the characteristic uses plain
`PERMISSION_READ | PERMISSION_WRITE`, not the `_ENCRYPTED` variants. Note that while bonded
the peer advertised its *public* address; unpaired it uses a random one.

### E4 — a notification reply in the *server* role: PASSED (2026-12-26)

The Pixel 2 was the server with the tablet connected, its app on the launcher and the chat
with the tablet not on screen. The tablet sent `E4-PROBE-2-from-tablet`; the Pixel 2 raised a
`MessagingStyle` notification (channel `bluechat_messages`, `category=msg`, `actions=1`,
tag `-mTIIXTMrX8MoyYIiJZLY0wrogdSMYX_WwSdosh7qHg` — the tablet's peer id); the reply
`REPLY-FROM-NOTIF-1` was typed into the notification's own field and sent.

| | row | conversation | from us | status |
|---|---|---|---|---|
| Pixel 2 (server) | 36 | the tablet's peer id | yes | **`Read`** |
| Tablet (client) | 5 | the server's peer id | no | received |

`pending_messages` was empty, so nothing queued. `Read` means the tablet's read receipt came
back, so the round trip works over a link the server had no screen open for. This is the first
verification of a notification reply going out through `sendAsServer`: the earlier E4 run
(above) exercised only the client role.

Two details worth keeping:

- **Tapping the notification body** opened the chat with `Tablet`, `Connected · Encrypted` —
  the right conversation. Leaving that screen again released the visibility suppression, so
  the next inbound message notified normally.
- **The reply is stored under the direct conversation only**, with no `broadcast` mirror. That
  is right: the mirror in `IncomingMessageCoordinator` is for *inbound* direct messages in the
  server role, not for what we send.

### There is no Group Chat notification, so a reply can never broadcast (2026-12-26)

Looked for while trying to test "reply to the server's Group Chat notification": that path does
not exist. `MessageNotifier.showMessage` has exactly one caller
(`IncomingMessageCoordinator.notify`), and it is passed the **direct** conversation with the
sender. The group thread is written to storage as a mirror but is never notified, so no
notification ever carries `broadcast` as its conversation id — on either platform.

The consequence is that `MessageSender.reply`'s `if (conversation.isGroup) return broadcast(...)`
branch is **unreachable from a notification**. A reply always resolves `isGroup = false` and
goes to the one sender through `sendAsServer`.

This looks like the right behaviour rather than a defect — one notification per sender, and a
reply goes back to that person — but the group branch in `reply` is then dead code on the
notification path, and it is worth deciding deliberately rather than leaving it ambiguous. If
a group notification is ever wanted, M4's real group ids are the moment for it.

### Observation #2 — the rotated address, reproduced deterministically, and what it explains

The earlier observation (the picker serving a stale entry) now has a mechanism, caught with
three devices live.

The Pixel 2 (server) rotated its random advertising address during the session. The **tablet**
followed it and held a working link to `70:6F:BE:CB:9D:7B`. The **Pixel 7a** meanwhile still
had a link open to an *older* address, `48:9B:F8:EC:7C:0C`, which its own stack had carried
since `10:08:42` — an established connection keeps the address it was made with, so it
survives rotation. Pressing **Connect** in the chat closed that live link and dialled
`62:62:B3:72:6A:31`, the address the picker was still offering:

```
12:51:17.583 Bluechat/Central: connect 62:62:B3:72:6A:31 (closing the previous link to 48:9B:F8:EC:7C:0C first)
12:51:21.728 [..:7C:0C] aclStateChangeCallback: State:Disconnected, LE, Random, reason:22
12:51:47.673 connect attempt 1 to 62:62:B3:72:6A:31 failed: Disconnect detected
12:52:18.756 connect attempt 2 to 62:62:B3:72:6A:31 failed: Disconnect detected
12:52:50.825 connect attempt 3 to 62:62:B3:72:6A:31 failed: Disconnect detected
```

Three addresses are in play at once, and the one the UI offers is the dead one. Points worth
keeping:

- **The server saw none of the three attempts.** Its only `onServerConnectionState` in that
  window, at `12:51:21.156`, coincides with the *old* link closing. The server was healthy
  throughout — the tablet's messages went through it the whole time.
- **The stale entry carried a plausible −61 dBm**, which is what makes it convincing: the RSSI
  is from when the peer was last seen, not from now.
- **This explains the tablet's unreproduced episode earlier the same day** — five reconnects
  that the server never saw, while the server stayed advertised and the other client stayed
  connected. Same cause: dialling an address the peer has rotated away from. It is not
  mysterious and it is not specific to API 24.
- Each attempt costs a 30 s timeout, so the user waits 90 s to be told "Disconnect detected".

Connect also left the 7a **worse off than before it was pressed**: it had a working link, and
pressing Connect destroyed it to chase a dead address.

The fix is the one already named: reconnect by identity, not by remembered address. M1 puts a
stable name in the scan response and M3 a stable id in the profile; the auto-reconnect and the
in-chat Connect should match a *current* advertisement rather than replay a stored
`lastTransportId`, and the picker should expire entries it has not seen recently.

### Reconnect by identity — FIXED and device-verified (2026-12-26)

The fix for the rotated-address defect above. Three parts, all in the client:

1. **A cached advertisement expires.** `freshAdvertisement` only hands back an advertisement
   while the peer is still advertising that address (`BleDevice.NEARBY_WINDOW_MILLIS`), and
   `pruneStaleDevices` drops the kable objects with the scan results. Before, the cache was
   never pruned at all, which is why a dead address was dialled rather than refused.
2. **The target is resolved at the moment of dialling**, by name (`PeerAddressResolver`), in
   both `connect` and the auto-reconnect. The caller passes the identity it wants —
   `BleController.connect(deviceId, advertisedName)` — because after a restart nothing has been
   seen at the stored address, so there is no remembered name to match it by. The chat screen
   passes the contact's display name, but only when somebody actually named it: `displayName`
   otherwise falls back to a truncated peer id, which no peer advertises.
3. **A failed request no longer costs a working link.** Resolving and building the peripheral
   already happened before the previous link was detached, but the "no longer in range" branch
   set `ConnectionState.Disconnected` regardless — so asking for a peer who was not there took
   down the conversation in front of the user. It now reports only the error, and leaves the
   state alone while a link is up. A unit test pins this
   (`a connect to an unreachable address leaves a working link alone`); it failed on exactly
   that assertion before the guard.

The scan list is also pruned when the scan **stops**. Nothing prunes while no scan runs, so the
picker used to freeze as it was: that is how it came to offer a half-hour-old address at the
RSSI it had when last seen, and how the chat's "wait for the peer to advertise" was satisfied
instantly by a peer that had been gone that long. That wait now requires a *fresh* sighting.

**On the devices.** The 7a, fresh process (so both caches empty), chat opened from the chat
list, Connect pressed. Its stored address was `48:9B:F8:EC:7C:0C`; the Pixel 2 had meanwhile
rotated to a *fourth* address:

```
13:15:25.029 Bluechat/Chat:    connect: 48:9B:F8:EC:7C:0C never advertised, trying anyway
13:15:25.059 Bluechat/Central: connect: 48:9B:F8:EC:7C:0C has rotated; trying 5E:D0:21:A4:A2:88 (advertising "Pixel2")
13:15:26.385 Bluechat/Central: connected to 5E:D0:21:A4:A2:88, frame size 512
```

Connected in 1.4 s where it previously spent 90 s failing. The link is real, not merely open:
`AFTER-IDENTITY-FIX-1` arrived on the Pixel 2 filed under the 7a's **peer id**
(`GuXdlxECHp7W…`), so the handshake completed over the re-found address, with the group mirror
written as usual.

Verified against the intermediate build too: with the expiry in place but before the identity
hint, the same press reported "Device is no longer in range. Scan again." at once, without
touching anything — the safe failure, which is what the third part above is for.

**What is still not solved.** A peer that advertises no name cannot be followed, which includes
every peer seen from an API 24 device (M1 cannot put a name on the air there). And a namesake
could be dialled instead; the handshake catches it, but the user would see a connection to
the wrong person. Real certainty needs the peer id, and that only exists after a link is up.

### Defect #23 — stopping the server left its clients believing they were connected: FIXED (2026-12-26)

Two halves, because the first turned out not to be enough.

**Server half.** `stopAdvertising` went straight to `releaseRadio`, which calls
`gattServer.close()` — that releases *our* handle and says nothing to anyone. It now hangs up
on each client first (`dropClients`, `cancelConnection` per `BluetoothDevice`, tracked in
`clientDevices` the way MTUs already were), before the server it needs is closed. Deliberately
**not** done from `onAdapterOff`: with the adapter gone the stack has already dropped every
connection and the binder behind those calls is dead.

**Client half — the one that actually tells the user.** Cancelling is not sufficient, and the
device log says why: the **central owns the ACL link**, so after the server cancelled and
closed, the 7a's link stayed up and it went on polling RSSI happily. What the stack *does*
deliver is a service change, and the app ignored it. `KableCentralController.watchServices`
now follows kable's `peripheral.services` and drops a link whose peer no longer offers our
service, which turns a silent half-dead link into an ordinary drop — and so into a reconnect.
Only a non-null service list counts: it is null until discovery has run, and treating "not
discovered yet" as "gone" would kill every link as it came up.

**On the devices.** Pixel 2 server, 7a client, Stop Server pressed at `13:30:30`:

```
13:30:30.844 (p2) cancelConnection() - device: 74:20:2B:0B:79:D8
13:30:30.845 (p2) cancelConnection() - device: 77:0E:FE:39:B1:44
13:30:30.846 (p2) close()
13:30:31.473 (7a) onServiceChanged(..:B8:D7)
13:30:31.946 (7a) link to 62:C4:B8:EE:B8:D7 no longer offers the chat service; dropping it
13:30:31.976 (7a) link to 62:C4:B8:EE:B8:D7 dropped: null
13:30:32.023 (7a) reconnect attempt 1
```

**1.1 s** from Stop to the client knowing, where it used to show "Connected · Signal excellent ·
Encrypted" for minutes. It then reconnected five times, failed (the server really is gone) and
settled on "Lost the connection and could not get it back." — truthful, and the state the
screen should be in. `KableCentralControllerTest` pins it with a fake whose service list loses
our uuid; the test fails without `watchServices`.

**The client half needs API 31.** The same Stop left the API 24 tablet showing
"Connected · Encrypted" indefinitely. Its stack *does* receive the indication and confirm it —

```
13:34:50.681 E/bt_btif: bta_gattc_process_srvc_chg_ind: service changed s_handle:0x0001 e_handle:0xffff
13:34:50.682 I/bt_att : GATTC_SendHandleValueConfirm conn_id=9 handle=0x3
```

— but never surfaces it: `BluetoothGattCallback.onServiceChanged` was added in **API 31**
(Android 12), so there is nothing for kable to publish below that. The Pixel 2 (API 30) is in
the same position when it acts as a client. Below API 31 a client still only finds out when a
send fails, so the server half is all the protection there is. A "goodbye" envelope before the
server closes would cover every version, and is worth considering with M4.

### Observation — an API 24 client cannot follow a rotated address either

Confirmed while re-testing the above: the tablet's in-chat Connect reported "Device is no
longer in range. Scan again." and could not follow the Pixel 2's rotation, because the identity
the resolver matches on is M1's advertised name and that never arrives at API 24 (see the M1
entry above). The picker still works — it dials an address it has just seen — so the tablet
connects from **New chat** and not from the chat list. This is the limitation named in the
reconnect-by-identity entry, now seen rather than predicted, and another argument for raising
`minSdk`.

### M3 — the namesake hint: PASSED (2026-12-26)

Design §5.4: someone you know turning up with a new key is a new contact, which is right, but
it must not pass for the one you know.

Set up with the third device, so nothing had to be wiped: the tablet was renamed `Pixel2` in
Settings, put into Server Mode, and the 7a connected to it from **New chat**. The 7a then held
two contacts with that name and different keys:

| contact | `firstSeenAt` | which device |
|---|---|---|
| `PU0ffeIURhNqg83PBRCk…` | 1798270637334 | the real Pixel 2 |
| `-mTIIXTMrX8MoyYIiJZL…` | 1798288847987 | the tablet |

Contacts showed exactly what `olderNamesakeOf` specifies — the hint on the **newer** one only:

```
● Pixel2
  Connected · You already have a contact named “Pixel2”

  Pixel2
  Last seen 11 min ago
```

**Nit, not a defect:** on a 1080 px phone the row truncates to "You already have a contact
na…", so the part that carries the warning is the part cut off and a sighted user sees a status
followed by an unfinished phrase. The full string reaches the accessibility tree, so it is
spoken in full. Worth letting the supporting line wrap to two.

### M1's advertised name does not go *out* from API 24 either

The earlier entry recorded that an API 24 device cannot read a peer's advertised name. Setting
up the namesake test showed the other direction: with the tablet advertising as a server, the
**Pixel 7a** — which reads the Pixel 2's name perfectly well — listed it as `Unknown device`
at `6F:1F:BC:7D:C0:C8 · -46 dBm`. The 7a only learned `Pixel2` from the profile, on connect.

So an API 24 device is nameless in the picker **in both directions**. Collected with the other
two findings of the day, a device below API 26:

- cannot show who a peer is before connecting, and cannot be shown,
- cannot follow a peer's rotated address (the identity matched on is that name),
- is not told when its peer's server stops (`onServiceChanged`, API 31).

Each is survivable alone. Together they are the case for raising `minSdk`, which is still open.

### A rename reaches an already-connected peer, without a reconnect (2026-12-26)

Seen while putting the tablet's name back after the namesake test. The tablet was renamed
`Pixel2` → `Tablet` in Settings while the 7a held an open link to it. Within about five
seconds the 7a's stored contact had changed from `Pixel2` to `Tablet`:

```
PU0ffeIURhNqg83PBRCk|Pixel2
-mTIIXTMrX8MoyYIiJZL|Tablet
```

and its Contacts list redrew on screen with no navigation and no reconnect — the namesake hint
simply went away, which is the "renaming either one makes it go away" clause of §5.4 verified
end to end.

This **qualifies an earlier note in this document** ("a running scan does not notice a peer's
rename"): that one is about the *advertised* name seen by a scanner. The *profile* name does
reach a peer we are connected to, at once. Two different paths, and only the scan-side one is
stale.

### Defect #23's server half works at API 24; only the client half needs API 31

The entry above records that the API 24 tablet, as a *client*, is never told when its peer's
server stops. The reverse is not true. With the **tablet as the server** and the 7a as its
client, Stop Server gave the full chain in 2.2 s:

```
13:46:57     (tablet) Stop Server pressed
13:46:58.570 (7a) onServiceChanged(..:C0:C8)
13:46:59.126 (7a) onSearchComplete(..:C0:C8, _, 0)
13:46:59.135 (7a) link to 6F:1F:BC:7D:C0:C8 no longer offers the chat service; dropping it
13:46:59.149 (7a) disconnect()
```

So `cancelConnection` before `close()` runs perfectly well on API 24 — an old device can tell
its peers it is going away, it just cannot be told. That narrows the limitation usefully: the
API 31 floor applies to the **client** role alone, and a pair is only blind when the *client*
is the old one.

### Defect #25 — a chat opened from the chat list had no name: FIXED (2026-12-26)

Open the same conversation from the picker and the top bar said `Pixel2`; open it from the
chat list and it said **`Chat`**, the placeholder for a screen that has no peer name.

Cause: `ChatViewModel`'s title comes from `PeerDirectory.observeDisplayName(transportId)`,
and the route argument is *whichever id was known when the chat was opened* — the peer id from
the chat list, a transport address from the picker. The lookup behind it understood only the
address (`WHERE lastTransportId = :id`), so a peer id matched nothing and the name came back
null.

`observeConversationKey` reads the same row and was only accidentally right: it falls back to
the argument it was given, and for a chat opened from the chat list that argument already *is*
the conversation key. So the messages appeared under the right conversation while the name
did not appear at all, which is why this looked like a display quirk rather than a failed
lookup.

The query now matches either column, with the `contactId` match preferred so the answer stays
deterministic. The two can never collide in practice — a peer id is a key or an old UUID, an
address is a MAC.

Verified on the 7a: the same chat, opened from the chat list, is now titled `Pixel2`.
`PeerDirectoryImplTest` covers both directions; reverting the lookup to `lastTransportId`
alone fails exactly the peer-id case. Note the Room `@Query` itself has no test harness in
this project, so the SQL is covered by the device run rather than by the suite.

**Still open, visible in the same screenshot:** the top bar reads `Not connected · Encrypted`.
The badge describes the *contact* — that this peer's build seals — not the link, and there is
no link at all here. It should not claim encryption while nothing is connected.

### The `Encrypted` badge showed while nothing was connected: FIXED (2026-12-26)

The chat's top bar read `Not connected · Encrypted`. The badge describes the **link** — M3's
"who is at the other end", F1's "and it is sealed" — so with no link there is nothing for it
to describe, and claiming a protected channel where there is no channel is the wrong way to be
wrong about security. `ChatTopBar` now shows it only while `connectionState` is `Connected`,
which is what the signal-strength indicator one line above already did.

Connected, the badge is sound: it is read from the contact's announced capabilities, and
between two builds that announce `sealed` a link is sealed or refused (F1), so "connected and
the peer seals" does imply this link is sealed.

**A second bug came out of the same thread, and it is the more instructive one.**
`ServerChatViewModel` set `isConnected` from the live client list, with a careful comment about
the indicator needing to be able to say "away" (defect #19). But **nothing reads**
`ChatUiState.isConnected` — the top bar reads `connectionState`, which that screen never set,
so it defaulted to `Connected` and the server's chat claimed a client was there whether or not
it was. Two of its tests asserted on the unread field and passed throughout.

Fixed by setting `connectionState`, pointing those tests at it, and **deleting
`ChatUiState.isConnected`**, which had three writers and no readers. Leaving a field that looks
like the answer next to the bug it was supposed to prevent is how this happened; removing it
means the next person cannot "fix" a display bug by writing to it again. Reverting the
ViewModel change now fails `the indicator says away while the client is not connected`, which
it did not before.

Verified on the 7a: disconnected the bar reads `Pixel2 · Not connected` with no badge;
connected it reads `Pixel2 · Connected · Encrypted`.

### The namesake warning was cut off mid-sentence: FIXED (2026-12-26)

On a 1080 px phone the contact row read `Last seen 19 min ago · You already have a contact
na…`. The supporting line was capped at `maxLines = 1`, and the namesake warning is appended
*after* the reachability, so the half that gets cut is the half worth reading — a status, then
an unfinished warning about a new key under a known name. The full text did reach the
accessibility tree throughout, so a screen reader heard all of it; only the screen was short.

`maxLines = 2`. A row whose text fits on one line still takes one, so ordinary rows are
unchanged — verified in the same screenshot, where the row above stays single-line.

**A second, smaller thing came out of setting the test up.** Renaming a contact to exactly the
name it already announces produced `Tablet · Calls itself “Tablet”`. The comment above that
branch says the claimed name is shown "only when it differs", but the condition never compared
the two, so a local rename that changed nothing still announced itself. Now it compares.

Neither has a test: the detail line is built inline in the composable and this project has no
Android UI tests, so both are covered by the device run alone. The reproduction is worth
recording — a **local rename** (Contacts → ⋮ → Rename) makes two contacts namesakes with no
radio involved, which is far easier than renaming a second phone and waiting for the profile
to propagate.

### Defect #26 — a client chat sent its messages over whoever's link was up (2026-12-27)

Found by reading the code, not on a device, while looking for the next task; confirmed by a
test before anything was changed.

There is one central link for the whole app, and `BleController.send(messageId, body,
conversationId)` takes no peer — it writes to that link. `ChatViewModel.sendMessage` called
`sender.sendAsClient(key, text, topicId)` **without** `peerAddress`, and the sender's guard is

```kotlin
val connected = client.connectionState.value == ConnectionState.Connected &&
    (peerAddress == null || client.connectedDeviceId.value == peerAddress)
```

so a null `peerAddress` short-circuits the second half to true.

Connect to Bob, press back, open **Alice's** chat from the chat list, type: the message went to
**Bob**, was stored in **Alice's** thread and shown as Sent. Under F1 it was sealed to Bob's
key, so Bob could read it. Two taps, no namesake or rotation needed.

The guard already existed — `reply()` passes `address`, so the notification path was never
affected. Only the chat screen passed nothing, which reads as an oversight rather than a
decision.

Everything else on that screen read the same global controller: the chat showed another peer's
connection state (and so, since yesterday, its `Encrypted` badge), another peer's signal bars,
another peer's typing, and `canDisconnect` offered to drop a link belonging to a different
conversation. Draining the outbox was the same bug in bulk. All of it is now gated on
`linkIsOurs` — whether the live link's address is this conversation's peer's — and unknown
counts as ours, since a null `connectedDeviceId` means there is no link and the connection
state says so anyway.

**A trap this fix walked into first.** Comparing against the contact's address is only right if
you keep reading it. The first version took a snapshot through `contactFor`, which is one-shot:
after the controller follows a rotated address (E2) the contact is rewritten, the snapshot goes
stale, and the chat would have called its *own* peer's link somebody else's — permanently
Disconnected with every message queueing, which is worse in the common case than the bug being
fixed. `PeerDirectory.observeContact` was added for this, over the either-key query from
defect #25, and `the chat follows its peer to a rotated address` fails against the snapshot
version.

Not device-verified: the rig was unplugged. Three unit tests cover it, each checked against the
unfixed code. Worth confirming on the phones, since this is the send path.

### Defect #27 — a server chat is bound to the client's address, and a rotation orphans it (2026-12-27)

Found while verifying #26 on the devices, then reproduced deliberately three times.

Open a client's chat from the server screen, and while it is open let that client reconnect —
which it does on a **new** BLE address, because the address rotates on every radio cycle. The
screen does not follow:

| | before the client reconnects | after |
|---|---|---|
| title | `SevenB` | **`Chat`** |
| status | `Connected · Encrypted` | **`Not connected`** |
| the client really is | connected | **still connected**, listed on the server screen at its new address |

A message typed into the orphaned screen is recorded **`Failed`** — honest, and
`ServerChatViewModel` never produces `Queued` (defect #19), so nothing is silently lost. But
it is filed under the **dead address**, which creates a brand new conversation:

```
68:70:35:F0:48:93 | ORPHAN-PROBE | Failed      <- a new conversation, keyed on a dead address
GuXdlxECHp7W_0rjE1| ... 22 messages ...        <- SevenB's real conversation
```

so the chat list gains a phantom row titled with a raw MAC address, above the real one, and
marked Connected.

Cause: `ServerChatViewModel` is built from the route `serverChat/{clientId}`, whose argument is
the client's **transport address**, and the title, the connection state, the conversation key
and the send all hang off it. An address is not an identity — the project's own rule is "do not
key new persistence on MAC/UUID" — and once it rotates, nothing on that screen can find the
peer again. `observeConversationKey` falls back to the argument it was given, so the stale
address becomes a conversation id.

This is the server-side mirror of #25 and #26. The client chat was taught to resolve and then
*follow* its peer; the server chat still keys on the address it was opened with. The fix is
the same shape: resolve the peer id when the screen opens and hold that, taking the current
address from the contact rather than from the route argument.

**Fixed 2026-12-27** (`f1aa395`), at the layer that owns the fact rather than in the screen.
The server already knew: `LinkGate.peerId` is set when a link is admitted, and `publish()` was
dropping it one line before the UI saw it. Now `ConnectedClient` carries `peerId`, and
`sendTo`/`sendReadReceipt` take a peer id and let the server resolve the link -- so a send to
an address the peer has already left can no longer be expressed.

Two things the fix turned up. A rotation briefly leaves **two** entries for one peer, since the
new link is a new entry and the old one goes only when the platform reports it gone (late on
iOS); resolving by identity could then pick the dead one, so an admitted profile now drops any
other link claiming that peer. And addressing by identity would have lost the "connected but
silent" diagnostic, because a peer mid-handshake cannot be named yet -- `awaitLinkFor` waits
out a handshake while any connected client is still unidentified.

Re-verified on the devices, same scenario as the reproduction:

| | before (`bd8950b`) | after (`f1aa395`) |
|---|---|---|
| the open chat after the client reconnects | `Chat · Not connected` | `SevenB · Connected · Encrypted` |
| a message sent there | **`Failed`** | **`Read`** |
| filed under | `68:70:35:F0:48:93`, a new conversation | `GuXdlxECHp7W…`, SevenB's own |
| chat list | gained a phantom row named after a MAC | unchanged |

The client's address had genuinely rotated (to `72:DF:0B:B2:CA:E4`), and no new phantom
appeared; the one from the reproduction is still there, because cleaning it would need a
migration. The group thread was checked too and is unaffected -- it is keyed on `broadcast`
rather than on a peer, and `sendToAll` fans out over links without needing an identity.

## Device session 2026-12-27 — three devices, verifying #26 and the two days before it

Pixel 7a (API 37, "SevenB"), Pixel 2 (API 30, "Pixel2"), Huawei MediaPad (API 24, "Tablet").

### Defect #26 — confirmed on hardware, before and after

The fix was written from reading the code, so the first job was to prove the bug was real on a
phone. The pre-fix build (`e8c3e1a`) was built in a worktree and installed on the 7a, and the
same scenario run on both builds: 7a connected to the Pixel 2, tablet switched off, then open
the **Tablet's** chat from the chat list and send.

| | pre-fix `e8c3e1a` | fixed `bd8950b` |
|---|---|---|
| Tablet chat header | `Connected · Signal excellent · Encrypted`, offering **Disconnect** | `Not connected`, offering **Connect** |
| message status | **`Sent`** | `Queued` |
| Pixel 2's database | **received it** (38 → 40 rows) | unchanged (40 → 40) |
| tablet (switched off) | nothing | nothing |
| where the 7a filed it | Tablet's conversation, as `Sent` | Tablet's conversation, as `Queued` |

So on the old build a message typed into the Tablet's conversation was delivered to the Pixel 2
and the sender was told it had been sent. Under F1 it was sealed to the Pixel 2's key. That is
the defect, reproduced exactly as the unit test described it.

The outbox half held up over the whole session: two messages queued for the Tablet stayed
keyed on the Tablet's peer id through repeated connects, disconnects and reconnects to the
Pixel 2, survived a `force-stop` of the app, and were delivered **to the Tablet** when its
server came back. The Pixel 2 never received any of them.

### Other results

| Check | Result |
|---|---|
| E2 reconnect by identity, **overnight** rotation | **PASS** — `5B:35:…A4:E6 has rotated; trying 67:4B:…03:10 (advertising "Pixel2")`. A stored address a day old, resolved by name |
| E2 again after a forced rotation | **PASS** — `67:4B:…03:10 has rotated; trying 78:92:…25:4E` |
| Defect #23, server stops while a client is connected | **PASS** — `no longer offers the chat service` 4 s after Stop, then reconnect attempts, settling on "Lost the connection and could not get it back." |
| `MAX_RECONNECT_ATTEMPTS` now declared once | **PASS on device** — the banner counted "attempt 2 of 5", "4 of 5", and the controller gave up after 5 |
| `ServerChatViewModel` reporting its client's absence (fixed 2026-12-26, until now only unit-tested) | **PASS** — the server's chat went to `Not connected` with the badge gone when the client left |
| `Encrypted` badge gated on a live link | **PASS** — absent on every disconnected screen, present when connected |
| Two-way messaging, both roles | **PASS** — client→server, server→client, read receipts |
| **E4 reply from a notification after the app is swiped away** | **PASS** — the last untested E4 case. A recents swipe does not kill the process, because the session service is a foreground service; the message arrived, raised a `MessagingStyle` notification with its Reply action, and the reply reached the Pixel 2 and came back `Read` |
| A `force-stop`ped peer | **Correct, and worth knowing.** Nothing arrives and no notification is raised — Android will not restart a force-stopped app for a BLE event — and the **sender is told `Failed`**, not `Sent`. The queue survived the kill intact |
| API 24 tablet in the picker | unchanged — still `Unknown device`, nameless in both directions |

### Left on the devices

Test traffic on all three, and on the Pixel 2 a phantom conversation titled
`68:70:35:F0:48:93` — the junk conversation from defect #27, kept as evidence. It can be
deleted from the chat list whenever it is in the way.

### Three-way verification of the #27 fix (2026-12-27)

Two peers is the smallest case that can show identity addressing working; it cannot show it
*discriminating*. So the fix was re-tested with all three devices: the Pixel 2 as server, the
7a and the tablet both connected as clients.

| Check | Result |
|---|---|
| The server lists both, each at its own address | **PASS** — `SevenB 72:DF:0B:B2:CA:E4`, `Tablet 5B:35:BF:AB:BD:3D` |
| A message sent from SevenB's chat | **PASS** — `Read`; the 7a has it, the tablet has 0 |
| A message sent from the Tablet's chat | **PASS** — `Read`; the tablet has it, the 7a has 0 |
| **One client rotates while the other stays, chat open** | **PASS** — the 7a went `72:DF:…CA:E4` → `49:40:DF:0B:5C:D9`; the tablet did not move; the open chat stayed `SevenB · Connected · Encrypted` where before the fix it became `Chat · Not connected` |
| **A send to the rotated peer, with another client connected** | **PASS** — the message the old build would have mis-sent or failed came back `Read`, reached the **7a** (1) and **not** the tablet (0), filed under `GuXdlxECHp7W…` |
| The other peer is unaffected by the rotation | **PASS** — a send to the Tablet afterwards: tablet 1, 7a 0 |
| Group broadcast | **PASS** — one `sendToAll` reached **both** clients |
| Replies from both clients at once | **PASS** — filed under their own peer ids, each mirrored to `broadcast` as designed |
| New phantom conversations | **none** — the only MAC-named row is the single pre-fix one from the reproduction |

The eviction of a stale duplicate link did not fire here, and that is expected: Android reports
a disconnect promptly, so the old entry is gone before the new one arrives. It is the slow-
callback case — iOS, which learns only when notifications stop — that needs it, and that is
covered by `a peer that comes back at a new address leaves no old link behind - defect 27` and
`sendTo follows a peer to its new address - defect 27`, both of which fail without it.

## Device session 2026-12-27 (second) — M5 export and import, Pixel 7a (Android 17) and Huawei MediaPad (API 24)

The M5 UI and the Android file I/O, taken to hardware the same afternoon they were written.

### #28 — import was unreachable on every real install

**Where:** `BackupServiceImpl.canImport`.

**Symptom:** on the Pixel 7a the Import section said "This phone already has an identity" — and
it would have said the same on a phone taken out of its box.

**Root cause:** `canImport()` required `keyStore.load() == null`. But Koin's
`single<LocalIdentity> { KeyPairIdentity.loadOrCreate(get()) }` mints a key the first time
anything resolves it, which happens during startup. So a key always exists by the time anyone
can reach the screen, and the condition could never hold. **All 350 unit tests passed**, and one
of them — `an identity alone is enough to make a phone refuse an import` — asserted the broken
rule on purpose: the fakes let a phone have no key, which a real one never can.

**Fix:** emptiness is measured by history, not by the key:
`contacts.getAll().isEmpty() && messages.getAll().isEmpty()`. A key on an install with no
contacts and no messages has never been announced to anybody, so replacing it loses nothing.
The test was inverted to `a freshly minted key does not stand in the way of an import`, and the
UI copy on both the refusal and the offer was rewritten to talk about contacts and messages.

**Re-verified:** below.

### Export — verified on both devices

| Check | Result |
|---|---|
| SAF save dialog opens, API 37 and API 24 | PASS — the API 24 tablet needs a real folder; "Recent" cannot be saved into |
| Suggested name | PASS — `bluechat-export-2026-12-27.bluechat`, today's date |
| File written | PASS — 17 078 bytes (7a, larger history), 6 874 bytes (tablet) |
| Magic and header | PASS — `BLUECHAT`, then `{"format":1,"kind":"Full","createdAt":…,"kdf":"PBKDF2-HMAC-SHA512","iterations":210000,"salt":…}` |
| Nothing readable in the clear | PASS — no message text, contact name or peer id anywhere in the file |
| Passphrase cleared after a save, kept when the chooser is dismissed | PASS |

### Import — full wipe and restore of the tablet

The tablet exported Identity **and** history (2 contacts, 19 messages, own peer id
`-mTIIXTMrX8MoyYIiJZLY0wrogdSMYX_WwSdosh7qHg`), then `pm clear com.bluechat`.

| Check | Result |
|---|---|
| Fresh install offers the import | PASS — only after fix #28; before it, refused |
| Header described before the passphrase is asked for | PASS — "An identity and a history, exported 14:29." |
| Import of a Full bundle | PASS — "Imported: 2 contacts and 19 messages." |
| Messages restored | PASS — all 19 byte-identical to the pre-wipe database (`diff` clean) |
| Contacts restored | PASS — both, with their peer ids |
| **Identity restored** | PASS — fingerprint `400C 101D 31A5 106D 19AD`, which is SHA-256 of the pre-wipe peer id; survived a force-stop and relaunch, so it reached the Keystore-backed store |
| **The restored key works on the radio** | PASS — the tablet connected to the 7a's server; the 7a listed it as **"Tablet"**, so the handshake signature verified against the contact it already had |
| A message sent with the restored key | PASS — `RESTORED-IDENTITY-WORKS` filed on the 7a under `-mTIIXTMrX8M…` |
| No new contact on the peer | PASS — the 7a still has exactly 2 contacts |

### Not covered

iOS file I/O (share sheet and `UIDocumentPickerViewController`) compiles but has never run —
no Mac. (Run on simulators on 2026-12-28, and broken: #45–#47.) "Remove this identity from this
phone" (design §6.3) is not built.

## Device session 2026-12-27 (third) — design §6.3, "Remove this identity from this phone"

Huawei MediaPad (API 24). The tablet was removed and restored again, so it ends this session
exactly as it began it.

### #29 — an imported identity did nothing until the app was restarted

**Where:** `KeyPairIdentity`, and anything holding `LocalIdentity`.

**Symptom:** none visible, which is why it shipped in `f759d51`. The import said "Imported" and
the database was right, but the running process kept signing with the key it started with.

**Root cause:** `KeyPairIdentity` holds the private key in a constructor field, and Koin binds
`LocalIdentity` as a `single`. Replacing the stored key changes nothing already built. Anyone who
imported and then started chatting would have announced the *minted* peer id while their
database described the imported one — messages filed under one identity, the peer seeing
another, and the two halves splitting apart at the next launch. The earlier device run missed it
because the tablet was force-stopped before its fingerprint was read, so the restart that made
it work was mistaken for part of the import.

**Fix:** `AppRestarter` (`domain/repository/`, bound per platform). An import and a removal both
end in `BackupUiState.finished`, which replaces the whole form with a panel that offers only a
restart. Android relaunches through the launcher intent and ends the process; iOS has no
supported way to relaunch itself, so `canRestart` is false and the panel asks the person to close
and reopen the app.

**Re-verified:** below — the restart button changed the process id, and only then did the
fingerprint change.

### §6.3 — verified

| Check | Result |
|---|---|
| Removal is not offered before an export | PASS — absent from the screen |
| Removal is offered after one | PASS — "This phone still holds the key" and the button appear |
| Confirmation names what goes, and that the export is the only way back | PASS |
| "Keep it" | PASS — 2 contacts and 20 messages still there |
| "Remove" | PASS — key, contacts, messages and conversations all 0 |
| The form is replaced, so nothing else can be done | PASS — no Export or Choose a file control remains |
| **"Restart Bluechat" really restarts** | PASS — pid 4761 → 6050 |
| A new identity after the restart | PASS — `CD57 03A6 3E5D 7BA3 09C7`, where it had been `400C 101D 31A5 106D 19AD` |
| Display name cleared | PASS |

### The restore, which re-tested import on the same build

| Check | Result |
|---|---|
| SAF did not overwrite the earlier export | PASS — saved as `bluechat-export-2026-12-27 (1).bluechat` |
| Header read before the passphrase | PASS — "An identity and a history, exported 15:05." |
| Import | PASS — "Imported: 2 contacts and 20 messages." |
| Import now demands a restart (#29) | PASS |
| Identity after the restart | PASS — back to `400C 101D 31A5 106D 19AD`, 2 contacts, 20 messages |

### Not covered

iOS: the file exchange and `IosAppRestarter` compile and have never run. `AndroidIdentityKeyStore.clear()`
also deletes the Keystore wrapping key; that path ran here, but only on API 24.

## Device session 2026-12-27 (fourth) — M4 route unification, all three devices

`SERVER_CHAT` and `ServerChatViewModel` are gone; `chat/{conversationId}` and `ChatViewModel`
serve a peer we dialled and a peer that dialled us.

### #31 — the merged screen offered Disconnect for a peer that dialled us

**Where:** `ChatScreen`, found on a device within minutes of the merge.

**Symptom:** the 7a's chat with its own client showed "Disconnect" in the top bar.

**Root cause:** `leavesConnection` was a parameter the *caller* passed, and the old
`SERVER_CHAT` composable passed `false`. One composable means one default, and the default was
`true`. Tapping it would have called `bleController.disconnectIntentionally()` and dropped
whatever the central was connected to -- somebody else's conversation entirely.

**Fix:** `ChatUiState.canDisconnect`, set by the ViewModel, which is the only thing that knows
whether the link on screen is ours. The parameter is gone. Two tests cover both answers.

### Verified on hardware

| Check | Result |
|---|---|
| Server role: 7a's chat with its client | PASS — "Tablet · Connected · Encrypted", **Back**, no Disconnect |
| Client role: 7a dialling the tablet | PASS — "Tablet · Connected · Encrypted", **Disconnect** offered |
| Server-role send | PASS — "Read" on the 7a, received by the tablet |
| Client-role send | PASS — received, filed under the sender's peer id |
| **Both roles file into one conversation** | PASS — `M4-SERVER-ROLE-ONE-SCREEN` and `M4-CLIENT-ROLE-VERIFIED` both under `-mTIIXTMrX8M…` |
| Title resolves to the peer, not the link | PASS — a client whose handshake had not finished still showed "Tablet", not its adapter name |
| Two clients at once, one screen type | PASS — `M4-ONLY-FOR-PIXEL2` reached the Pixel 2 and not the tablet; `M4-ONLY-FOR-TABLET-2` the reverse |
| Phantom address-keyed conversations | PASS — none created |

### Unexplained, and left open

Once during the session the Pixel 2's chat read "Not connected" and offered Connect while the
7a listed it as a connected client -- and a message sent from it **arrived anyway**. Restarting
the app and reconnecting gave the right indicator, and the contact's address matched the link
throughout, so the stale-address theory does not hold. It is not the unification: with a
client-role peer the new `when` reduces exactly to the expression it replaced. Most likely a
half-dropped link of the shape defect #23 describes, where one side still lists the other.
Recorded rather than diagnosed; worth watching for.

## Device session 2026-12-27 (fifth) — M4 §4.4, store-and-forward on the radio

Three phones: the 7a hosting, the Pixel 2 and the tablet as members. Nothing in the app can
create a group yet (§4.6's UI work), so the group was seeded straight into each stopped app's
database with `seedgroup.sh`, each phone listing the *other* members.

### #32 — no group message was ever signed

**Where:** every transport. Found by asking what the device test would show, before running it.

**Symptom:** none visible. The gate verified, the relay forwarded, the spool kept -- and nothing
in the app called `AuthorSignature.sign`, so every group message went out unsigned and the
second member's gate would have refused it. The whole of §4.4 was broken end to end.

**Why the tests missed it:** the relay's unit tests build their envelopes already signed. They
test the gate and the relay *given* a signed message, which is worth testing, and says nothing
about whether one is ever produced.

**Fix:** all three transports sign where they build the envelope -- not in `LinkGate.seal`,
which runs again on every hop and would re-sign as the host. Covered by `GroupRelayE2eTest`,
three phones in software, which is the smallest thing that can catch it: the point of a relay is
a message reaching a member it was never sent to. Removing the signing fails two of its four
tests while every relay unit test stays green.

### #33 — the host handed a member its own messages back

**Where:** `GroupRelayDao.since`. Found the same way.

**Root cause:** a member's watermark moves only on messages it *receives*, never on its own
sends, so its `since` never covers its own messages and every reconnection replayed everything
it had ever written in the group.

**Fix:** the backlog excludes the asker's own messages. Written as a failing test first.

### Verified on hardware

| Check | Result |
|---|---|
| Member asks on connect, host answers from its spool | PASS — `HOST-BACKLOG-OVER-THE-AIR` arrived |
| The relayed envelope is admitted by the member's gate | PASS |
| Filed under the group, under its author | PASS — `group-1`, sender `GuXdlxECHp7W…` |
| Watermark advances to the **author's** clock | PASS — `syncedUpTo = 1798400000000` |
| Reconnecting does not repeat it | PASS — host listed the member again, sent nothing, still one row |
| A group appears in the chat list once it has a message | PASS — shown as "Team" |
| Host re-advertises when Bluetooth comes back (#17) | PASS — incidental; it had been switched off |

The backlog was seeded as a message the **host** wrote, which needs no signature: for a member
the host *is* the link's peer. The author-signature path is covered in software only.

**Not verified on hardware:** the relay fan-out to a second member, and a member authoring a
group message at all. Neither is reachable: `Routes.forConversation` still sends every group to
the legacy `BROADCAST` screen, so there is no way to send into a real group from the UI.

### Two readings that were worth nothing, and why

The first "the message was not repeated" check passed while the member had **never
reconnected** -- the host showed no clients. A test that cannot fail proves nothing; it was only
caught by reading the host's client list beside the member's database, and then redone properly.

And `pushdb.sh` replaced `bluechat.db` while leaving the device's `-wal` and `-shm` beside it,
so SQLite replayed the old write-ahead log over the edited file on open and the seed vanished --
while `seedgroup.sh` printed its confirmation from the *local* copy, so it confirmed nothing.
Both now delete the device's WAL and read the count back off the device. A seeding script that
does not read back from the device is not evidence.

## Device session 2026-12-27 (sixth) — M4 §4.5, making a group in the app

The 7a hosting, the tablet as a member. This is the first session where the group was **made in
the app** rather than seeded into the databases.

### #34 — a group reached nobody, because members were never told it existed

**Where:** everywhere. Found by trying to use what had just been built.

**Symptom:** a group created on the host, with two members named, that neither member had ever
heard of. A member receiving a message for an unknown conversation files it as a **topic** with
whoever sent it (`conversationFor`), so the host's own messages would land in the wrong kind of
conversation and every *other* member's relayed message would be dropped as coming from a
non-member. Everything built in §4.4 -- signatures, relay, spool, watermark -- was unreachable.

**Fix:** `Envelope.GroupInvite`, sent by the host to each member on **every** connection, not
once at creation: a group is made from a list of contacts, most of whom are not nearby at that
moment, and an invite sent only then would reach nobody. Trusted only as far as the link, so an
invite can enrol you only in a group of the sender's own, and `rememberGroup` never changes the
host of a group it already knows.

### #35 — a member learned a group and got nothing that had been said in it

**Where:** `IncomingMessageCoordinator`. Found on the devices, immediately after fixing #34:
the tablet learned "Hiking" and received none of its messages.

**Root cause:** the two halves hang off different profiles. A member asks for catch-up when the
**host's** profile arrives; the host sends invites when the **member's** does. So on the
connection where a group is first learned, the asking has already happened, and skipped a group
that was not yet known. Its backlog waited for the next connection.

**Fix:** an invite catches up on the spot -- but only for a group it has **just** learned. The
first attempt caught up unconditionally and delivered every message twice: both requests go out
before either answer is filed, so the watermark stops neither. Two existing tests caught that
within a minute of writing it.

**Worth noting:** nothing de-duplicates a message by `messageUuid` on arrival. Here the cause
was removed instead, but the same duplicate would follow from D2's tap-to-retry, which the
write-deadline note already anticipated.

### #36 — a group we host offered a Connect button

**Where:** `ChatScreen` / `ChatViewModel`. Seen on the host's screen.

**Root cause:** the offline notice shows whenever the state is Disconnected. A hosted group's
screen is keyed on the group, not on a person, so Connect could only try the group's id as a
Bluetooth address -- the "a chat route argument is a conversation id, not an address" trap.

**Fix:** `ChatUiState.canConnect`, false for a group we host. The same pass made
`hostedGroup()` ask the directory whether we *host* the group rather than trusting the route to
have sent only hosted ones here, and `MessageSender.sendToGroup` refuse a group we do not host
-- without that check it stored the message and marked it Sent having reached nobody.

### Verified on hardware

| Check | Result |
|---|---|
| "New group" lists only contacts whose build announces `groups` | PASS — Pixel2 and Tablet |
| Creating writes a hosted group with both members | PASS — owner is this phone, members correct |
| An empty group appears in the chat list | PASS — "Hiking · No messages yet", the new query |
| It opens its own chat screen rather than the legacy broadcast one | PASS |
| Sending with **nobody connected** is stored, held, and marked Sent | PASS — one row, one spooled |
| A member connecting is told which group it is in | PASS — tablet learned "Hiking", host and other member listed, not itself |
| …and receives that group's backlog on the **same** connection | PASS — after #35; exactly one copy |
| No Koin failure from the new screen | PASS |

### The fan-out, on three phones

Run afterwards with all three: the 7a hosting "Hiking", the Pixel 2 and the tablet as members,
the group made in the app rather than seeded.

| Check | Result |
|---|---|
| Both members are invited on connecting | PASS — each learned "Hiking" |
| Each is given the group's backlog on that same connection | PASS — `made-from-the-UI` on both |
| A member's group chat reads Connected and offers Disconnect | PASS — it runs on the host's own link, like any topic |
| **A member's message reaches the other member** | **PASS** — the tablet holds `from-pixel2-to-everyone`, filed under Hiking and authored by the Pixel 2, a phone it has never connected to |
| The host files and spools it too | PASS — one row each, authored by the Pixel 2 |
| Exactly one copy of everything | PASS |

The tablet's gate believed the Pixel 2's name on that message only because the author signature
verified: the two have never exchanged a key, and `PeerIds.publicKeyOf` recovers it from the id
alone. This is the first time that path has run on radios rather than in the simulator.

**Still only in software:** iOS throughout.

## Device session 2026-12-27 (seventh) — M4 §4.4 step 4, read counts in a group

The 7a hosting, the Pixel 2 as its one member. Schema 15 wiped both databases, so this ran from
nothing: connect, make a group in the app, send, read.

### #37 — a group did not reach members who were already connected

**Where:** `IncomingMessageCoordinator`. Found by making a group with the member sitting there
connected, and watching it learn nothing.

**Root cause:** invites were sent when a member's *profile* arrived, which is to say on
connecting. A member already connected sends no new profile, so a group made with somebody
standing right there did not reach them until they had disconnected and come back.

**Fix:** `GroupInvites` with the two moments it actually needs -- `announceTo(peer)` when a peer
connects, for a group made while it was away, and `announce(group)` when a group is made, for
whoever is already there.

### #38 — the real servers dropped the group from a read receipt

**Where:** `AndroidBlePeripheralServer`, `IosBlePeripheralServer`, and both simulated
transports. Caught by the e2e test, not by the devices.

**Root cause:** widening `sendReadReceipt` to carry a conversation id changed four signatures;
four bodies still called the core with the old two arguments, so the id was accepted and
silently dropped. It compiles, and every existing test passes, because a direct chat's receipt
has no id to lose.

**Worth keeping in mind:** a parameter added to an interface is not carried by anything until
each body is looked at. The compiler is no help -- an unused parameter is legal.

### #39 — an unnamed group was called "Chat"

Naming a group is optional, and the chat list calls an unnamed one "Group Chat" while the chat
screen called it "Chat", which is what a nameless *peer* is called. The screen now falls back
the same way the list does.

### Verified on hardware

| Check | Result |
|---|---|
| Schema 15 wipes and recreates cleanly; no Koin failure | PASS — both phones started, no DI or Room error |
| A group made with a connected member reaches it at once | PASS — after #37, with no reconnection |
| A member's read sends a receipt naming the group | PASS — the host recorded it in `group_read` |
| The host counts and writes the count on its own message | PASS — `groupReaders=1, groupMembers=1` |
| The author's bubble shows the count | PASS — "✓✓ Read by everyone" |

The count's arithmetic for larger groups (1 of 3, two readers, a stranger refused) is covered by
`GroupReadTallyTest`, not on the devices: the tablet was left on an older build and never
re-registered as a contact after the wipe.

**Known and not fixed:** nothing re-sends a count, so an author that was away when its message
was read keeps the last tally it heard.

### Method note: a silent no-op edit

Two documentation updates this session claimed a test count that was never written, because the
string being replaced did not match and the replacement reported nothing. `CLAUDE.md` had read
378 for three commits while the commits said otherwise. Replacements in these files now assert
that they matched.

### #40 — a reply from a group's notification went to the wrong people

**Where:** `MessageSender.reply`. Found by auditing what had been recorded as unfixed, after
M4 §4.4 was finished.

**Symptom:** `reply` sent **every** group through `broadcast`, which calls `sendToAll` -- to
whoever is connected, naming no conversation. So a reply typed into an M4 group's notification
landed in the *legacy* group thread of whoever happened to be connected, including people not
in the group, while being filed locally under the group. The members it was meant for, if away,
never got it. Worse than failing, which at least shows.

**Fix:** `replyToGroup` reads the same two facts `Routes.forConversation` does -- a host has no
address of its own and fans out, a member reaches the group through the host, and only the
pre-M4 `broadcast` thread goes to everyone connected.

**Why no test caught it:** `InMemoryConversationFlags`, the conversation repository every e2e
test uses, marked `isGroup` only for the literal id `broadcast` and never set `hostId` or
`kind`. Every group id in a test therefore looked like a direct chat, so nothing that branches
on what a conversation *is* could be tested at all. The fake now reads the directory, as the
real query reads the `conversations` table.

## Open, and deliberately not fixed

Carried here so it is in one place rather than spread across commit messages.

**Kept current** -- last reviewed 2026-12-28, after M6 step 1.

| What | Where | Why it is left |
|---|---|---|
| A group's membership never shrinks | `rememberGroup`, `addMembersToGroupWeHost` | Nobody is removed on the strength of a message; leaving a group is M6's later work, not built. |
| M4–M6 have not run on an iPhone or iPad | — | Unit and e2e tests pass on the iOS simulator (2026-12-28). The radio side needs the devices (F2). The DAO tests run on Android only. |
| Stopping an iOS server cannot hang up on its clients (the server half of #23) | `IosBlePeripheralServer.stopAdvertising` | CoreBluetooth has no call for it. Clients notice the missing service themselves, which on Android needs API 31. |
| A member added to a group that already has an audience is given what was said before they joined | `PeripheralServerCore.groupBacklog` | Falls out of the spool, which is keyed on the group and not on when anybody joined. **Nobody has decided this is right**; it is the one open question M4 §4.3 left behind. Untested on phones. |
| `Routes.selectedConversationId` resolves the legacy `BROADCAST` route with `conversations.firstOrNull { it.isGroup }` | `Routes.kt` | Now also matches a real M4 group, so on a two-pane tablet the wrong row can be highlighted while the `broadcast` thread is open. A one-line fix (`it.isGroup && it.hostId == null`); cosmetic, and nothing else reads it. |
| A member closing somebody else's vote cannot be reached from the UI | `VoteCard` | Members are not offered the button, so the rule that their `close` is ignored is covered only in `GroupVoteE2eTest`, where an event can be sent directly. The rule is enforced on every device, not by whoever receives it first. |
| A v1 build and a v2 build cannot verify each other's group messages | `AuthorSignature.CONTEXT` | M6 step 1 moved the signing context to `bluechat-group-message-v2` when `Interaction` joined `Relayable`. Harmless while every phone is rebuilt together; **F0 has to handle it properly.** |
| The Huawei tablet's BLE will not reconnect after a disconnect until its app is restarted | — | Three device sessions running (2026-12-27, and twice on 2026-12-28). Not provoked by any of our code that we can see, and it clears every time with `am force-stop` plus a relaunch. Worth a look if it ever happens on the Pixels. |

## De-duplication by `messageUuid` (2026-12-27)

Closed the gap the table above listed. Intake writes through `ChatMessageDao.insertIfNew`, and
the coordinator returns without notifying when the message was already there -- a second
notification for something the user has read is the visible half of a duplicate.

Per **conversation**, not globally: the `broadcast` mirror (defect #14) stores a direct
message's id a second time on purpose. A blank id never matches, so a build that sends none
does not collapse into one message. One `@Transaction`, so two frames at once cannot both pass
the check.

Verified on the 7a (host) and the Pixel 2 (member):

| Check | Result |
|---|---|
| Four messages sent while the member was away | PASS — all four held |
| The member connects and is caught up | PASS — each **exactly once**, no duplicate `(conversationId, messageUuid)` anywhere in its database |
| A live message with the member connected | PASS — arrives, once |
| Nothing legitimate dropped | PASS — all five expected rows present |

The failure this guards against could not be produced on the devices: tap-to-retry (D2) does
not exist yet, and the §4.5 ordering fix removed the other known cause. The simulated
three-phone test replays the identical envelope, and fails without the check.

**Method note:** "Sent" on a host's group message means *held*, not delivered -- so four
messages reading Sent with an empty member database was not a regression, it was the member
not being connected. The `Connected clients (1)` on the host was the tablet. Check *which*
client before concluding anything from a count.

## The summary query, tested against a real database (2026-12-27)

The second gap from the table. `observeSummaries` had Room's build-time validation and one
look at a device behind it, which catches a query that will not compile and a conversation
that is missing -- not a wrong *number* on a row that is there.

This is the project's first DAO test, so it needed infrastructure: Room's Android builder
needs a Context, so `ConversationDaoTest` lives in `androidUnitTest` and runs under
Robolectric against a real in-memory database. The queries themselves are in commonMain and
are the ones iOS runs. 17 cases: what the list is made of (an empty group and topic appear, a
direct chat with no messages does not, one does once it has a message), the numbers on a row
(unread counts only inbound and unread, the preview is the newest message and says whose it
is, two messages in one millisecond break by insertion order), which contact is joined (a
topic takes its other member, a group takes its host, a group we host has no contact and is
still listed), ordering (pinned first, then recency, an empty group by when it was made),
archived rows returned and flagged, and the catch-up watermark.

Every one was negative-checked by breaking the query:

| Mutation | Caught by |
|---|---|
| Drop the UNION of made conversations | 5 tests |
| Drop `v.createdAt` from the ordering COALESCE | 2 tests |
| Join `conversation_members` in FROM instead of the subquery | the multi-member test — unread **2 → 4** |
| Let the watermark move backwards | the forward-only test |

One mutation taught me something: removing `LIMIT 1` from the member subquery changes
**nothing**, because a scalar subquery returns its first row regardless. The row-multiplying
danger is joining that table in the FROM clause, and that is what the test now pins.

The watermark was a separate line in the table; it is three lines of test once the
infrastructure exists, so it went in with this.

## Device session 2026-12-27 (eighth) — the read count an author never heard

The last of the three open items. All three phones: the 7a hosting, the Pixel 2 as the author,
the tablet as the second member. Two members are needed to produce this at all — a host sends
itself no receipt, so with one member a member's message can never be read by anybody.

**The fix:** the host re-sends on connection, beside the invites it already sends there. The
host is the one that knows, so it repeats itself rather than the author asking, which needs no
new envelope and no change on the member's side. `countsOwedTo` asks the same four questions as
the rest of §4.4, because the spool is searched by author and knows nothing about who may hear
the answer. Capped at 50 messages, newest first.

| Check | Result |
|---|---|
| The tablet re-registers and both members announce `groups` | PASS |
| A group made with both, both invited at once | PASS |
| The Pixel 2 (a member) authors; it reaches the host and the tablet | PASS |
| The author disconnects | PASS — the host shows one client left |
| The tablet reads it; the host records the read | PASS — a `group_read` row for the tablet |
| **The author, away, has no count** | PASS — `groupReaders` null, the old broken state |
| **The author reconnects and is told** | **PASS — 1 of 2**, and the bubble reads "✓ Read by 1 of 2" |

### #41 — the spoken label said "Sent" while the screen said "Read by 1 of 2"

**Where:** `Descriptions.describeMessage`. Found by reading the accessibility tree in the check
above rather than only the screenshot.

**Root cause:** a group message shows the read count in place of the tick, and the description
was still built from `deliveryStatus`. A sighted user saw the count; a screen-reader user was
told "Sent".

**Fix:** `describeMessage` uses `groupReadLabel` when a message carries a count. Re-verified on
the device: `You, 4 min ago: read-while-im-gone. Read by 1 of 2.`

**Worth keeping in mind:** a screenshot is not the whole UI. The count was right in the
database, right on screen, and wrong in the one place nobody was looking at.

## Device session 2026-12-27 (ninth) — starting a topic from the app

M4 §4.3's other half. `createTopic` had been built, tested and unreachable: no caller anywhere
in the presentation layer, so a topic could be made by a test and never by a person. The same
shape as #34, where a group reached nobody.

A topic's name is **required**, where a group's is optional: a group without one is still
obviously a group and the list calls it "Group Chat", but an unnamed topic is a second row
with the same person's name on it and nothing to tell them apart.

| Check | Result |
|---|---|
| "New topic" sits on the chat list beside "New group" | PASS |
| Only contacts announcing `conversations` are offered | PASS — both were eligible |
| No Start button with a person but no name | PASS |
| No Start button with a name but no person | PASS |
| Starting one writes a Topic with that one member | PASS — `d9f623c9`, member Pixel2 |
| It opens its own chat screen, titled | PASS |
| A message sent in it arrives **as a topic** on the other side | PASS — filed under `d9f623c9`, kind Topic, apart from the direct chat |

### #42 — the Start button sat under the keyboard

**Where:** `NewTopicScreen` and `NewGroupScreen`. Found by the button doing nothing: the taps
were landing on the keyboard, which quietly typed `.` into the name — the field read
`Holiday-planning..` before I noticed why.

**Root cause:** the button that finishes the job is a floating one at the bottom, and these
screens had no `imePadding`. The chat screen has had it since the iOS keyboard work; the two
pickers never did, and they are the two screens with a text field *and* a FAB.

**Fix:** `Modifier.imePadding()` on both Scaffolds. Verified on the device: the FAB moves from
y≈2200 to y≈1400 with the keyboard up, and creating now works without dismissing it first.

**Worth keeping in mind:** uiautomator reports a view's position in the app window, so the FAB
looked perfectly tappable in the dump while the IME sat on top of it. A control's bounds do not
tell you whether anything can reach it.

### #43 — a topic's name is known only to whoever started it

**Where:** the wire. Not fixed.

`Envelope.Text` carries the conversation id and nothing else, so `conversationFor` creates the
topic row on the receiving side with a null title. On the Pixel 2 the new topic therefore
appears as a second row labelled **"SevenB"** — identical to the direct chat, which is exactly
the confusion the required name was meant to prevent, moved to the other end.

**Fixed the same day** by `Envelope.ConversationUpdate` — see the session below.

## Device session 2026-12-27 (tenth) — a topic's name travels (#43 fixed)

`Envelope.ConversationUpdate` carries a conversation id and a title, and nothing else. No
owner: the owner **is** the sender, which the gate has already proved, so an update says no
more than "a topic of mine that you are in is called X".

Two moments, the same pair a group's invite uses: when the topic is made, for somebody already
connected, and on every connection after, for one made while they were away. Both transports
implement it, unlike the invite — a group's host is always the phone in Server Mode, but a
topic belongs to whoever made it, which may be the phone that dialled.

The rule the trust rests on is that **only an owner names its own conversation**.
`nameTopicOwnedBy` matches on `ownerId` and on `kind = 'Topic'`, so a peer can neither rename
a topic of ours nor reach a group through that door.

| Check | Result |
|---|---|
| A topic left nameless by yesterday's build is named on reconnecting | PASS — `d9f623c9` went from `(no name)` to `Holiday-planning..` |
| The recipient's chat list stops showing a second row labelled with our name | **PASS — #43 fixed**: it reads `Holiday-planning..` |
| A topic made **on the client** is named at once, over the client transport | PASS — the host learned `from-the-client`, owned by the Pixel 2 |
| Both phones' lists name every topic | PASS — three topics, each named, each owner correct |

**Worth keeping in mind — two mutations that proved nothing:**

- Removing `AND ownerId = :ownerId` from the naming query does not compile: Room rejects an
  unused query parameter. A mutation that silences a guard has to keep the parameter in play,
  such as `(ownerId = :ownerId OR 1 = 1)`. With that, the DAO tests fail as they should.
- The e2e tests exercise `InMemoryConversationDirectory`'s copy of the owner rule, not the SQL,
  so breaking the query leaves them green. The rule is written twice again, and only
  `TopicNamingDaoTest` covers the real one.

## Adding people to a group (M4 §4.3, 2026-12-28)

The last functional piece of M4. **No new envelope was needed**, which was the surprise: a
group's invite already carries its whole membership, and `insertMembers` ignores a conflict, so
a member's copy of a group *grows* when a fresh invite names somebody new. `GroupInvites`
already told every member on `announce`, and whoever was away on their next connection. So the
work was a host-guarded write and a screen.

**Everyone is told, not only the newcomer.** This is the half that is easy to get wrong: a
group message is accepted from a member and from nobody else, so a member who never hears of
the new membership refuses the newcomer's relayed messages — he would be shouting from
outside the group he had just joined.

| Check | Result |
|---|---|
| Only a host adds to its own group (real database) | PASS — 6 in `GroupMembersDaoTest` |
| Negative: the host guard lets anybody through | 3 of those 6 FAILED, as intended |
| Negative: tell only the newcomer | `AddMembersViewModelTest` FAILED, as intended |
| Negative: the chat screen forgets it hosts a group | the right 1 of 3 FAILED |
| A newcomer can write and the others get it (three simulated phones) | PASS |
| Full suite, iOS compile, APK | PASS — 517 tests, 0 failures |
| **On phones** | **PASS — see the session below** |

**A gap worth naming.** The e2e helper `add()` copies what `AddMembersViewModel.add` does
rather than calling it, because the simulated phones have no screens. So the e2e tests prove
the wire and not that the app uses it that way: mutating the ViewModel to tell only the
newcomer left them green, and only the ViewModel test caught it. The announcement is the
decision; the e2e is the mechanism.

## Device session 2026-12-28 (eleventh) — adding people to a group, on three phones

Group `43d9acc6` "add-test", hosted by the 7a, made with the Pixel 2 as its only member, then
the **tablet added to it while the tablet was switched off**. That order is the point: it
separates the two halves of the announcement, because the newcomer cannot be the one who tells
the others.

| Check | Result |
|---|---|
| "Add people" on the group's top bar, as its host | PASS |
| The picker leaves out whoever is in already | PASS — only "Tablet" offered, with "1 already in this group." |
| Add stays hidden until somebody is ticked | PASS |
| The host's membership grows | PASS — Pixel 2 + Tablet |
| **The member already in is told, while the newcomer is still offline** | **PASS — the Pixel 2 went from `[host]` to `[host, Tablet]`** |
| The newcomer learns the group on connecting | PASS — with `[host, Pixel 2]`, the people already in, not just the host that invited it |
| A member's copy offers no "Add people" | PASS — the tablet's `add-test` has no such action |
| The newcomer writes and the earlier member gets it | PASS — `Hello-just-added` reached the host and was relayed to the Pixel 2, filed under the group and attributed to the tablet |

The last row is the one that proves the announcement matters rather than merely happening: the
Pixel 2 accepted a group message from a sender who was not in its membership until the add.

**Two notes from the session, neither a defect in this work.** The tablet's BLE failed three
connection attempts with "Disconnect detected" right after its radio was switched on, and
connected on the first try after the app was restarted. And `settings get global bluetooth_on`
reported `0` on the tablet while Bluetooth was in fact on -- on that Huawei build the global is
not the truth; the Bluetooth settings screen is.

## Device session 2026-12-28 (twelfth) — votes on three phones (M6 step 1)

Group `04aa270a` "vote-test" hosted by the 7a with both the Pixel 2 and the tablet in it.
Schema 15 -> 16 wiped every database first, so contacts, the group and the vote were all made
fresh. Worth noting the wipe happens on the first database *open*, not at install: the 7a was
empty straight away and the Pixel 2 still had six conversations until its app was launched.

| Check | Result |
|---|---|
| "Start a vote" on the chat's top bar, beside "Add people" | PASS |
| The question reaches both members | PASS — same `interactionId` and author on all three |
| A member's answer reaches the **other member** through the host | PASS — the whole point of a vote in a group |
| Every phone reaches the same tally | PASS — 2 yes 1 no, then 1 yes 2 no |
| Each phone shows its own answer | PASS — "You voted yes" / "You voted no" on the same tally |
| Changing your mind replaces your answer everywhere | PASS — and the log keeps **both** answers; the rules pick the later one |
| Only the starter is offered Close | PASS — the host's card had it, neither member's did |
| Closing reaches everybody | PASS — "Closed." everywhere, and the buttons gone |
| A member away is given the vote when it comes back | PASS — the tablet was handed the question *and* the answer it missed, through the spool |

### #44 — a vote could be heard but not answered

**Where:** `VoteCard`. The one-sentence accessibility label sat on the whole `Card` with
`clearAndSetSemantics`, which clears **descendants** -- so the Yes and No buttons were not in
the accessibility tree at all. A screen-reader user could hear "Vote. Pizza tonight? No answers
yet." and had nothing to answer with.

**Found by** reading the accessibility tree on the device: the card was one node, not
clickable, with no children. The screenshot looked perfect. Same lesson as #41 -- the tree is
where this class of defect lives.

**Fix:** the sentence covers only what the card *says* (question, tally, closed), and the
buttons sit outside that scope with their own labels. Re-verified on all three phones: the
label and `Yes`/`No` are now all present, and `Close` only on the starter's.

**Not reachable from the UI, so only the simulation covers it:** a member closing somebody
else's vote. Members are not offered the button, so the rule that their `close` is ignored can
only be exercised where an event can be sent directly -- `GroupVoteE2eTest` does that.

**The tablet's BLE needed an app restart twice more** before it would connect, the same as the
previous session. Not a defect in this work, but it is now three sessions running: something
about that Huawei's central is unreliable after a disconnect, and restarting the app clears it
every time.

## Device session 2026-12-28 (thirteenth) — the two-pane highlight, and schema 17

Schema 16 -> 17 (`conversations.leftAt`) wiped all three databases again, so this doubled as a
regression pass over M4 and M6 on a fresh install. Group `eab66c7e` "leave-test", hosted by the
7a with both the Pixel 2 and the tablet.

### The row highlight (`selectedConversationId`), measured by pixel

The legacy `broadcast` route resolved its row with `firstOrNull { it.isGroup }`, written when
`broadcast` was the only group there could be. An M4 group is `isGroup` too, so a list holding
one first highlighted the wrong row. Fixed by matching `Conversation.BROADCAST_ID`.

Two things made this awkward to verify, both worth knowing next time:

**The receiver has no `broadcast` row at all.** A host's "to all clients" message goes out as
`Envelope.Text` with *no* `conversationId`, so a member files it as an ordinary direct message
from the host -- the `broadcast` thread exists only on the phone that sent it (the mirror of
defect #14 is on the sender's side). So the two conversations this defect needs can only be in
one list on the **host**, which is a phone, not the tablet. A Pixel 7a in landscape is 914 dp,
over the 700 dp threshold, so the host itself was the two-pane device.

**uiautomator does not report the highlight as `selected`.** `ConversationRow` sets
`semantics { this.selected = ... }`, and the dump shows the open row as
`checkable="true" checked="true" selected="false"`. Nothing anywhere reports `selected="true"`,
so grepping for it concludes the highlight is broken when it is not. The information *does*
reach the accessibility tree, under `checked` -- worth remembering before filing an a11y defect
that is a mapping difference.

Measured instead from a screenshot, sampling the row backgrounds:

| With the broadcast thread open | Background |
|---|---|
| its own row ("Group Chat") | `(125, 56, 125)` — highlighted |
| the real group's row ("leave-test") | `(18, 22, 21)` — the pane background |

PASS: the open thread's own row is highlighted and the real group's is not.

### Regression after the schema bump

| Check | Result |
|---|---|
| Schema 17 applied, `leftAt` present, databases wiped | PASS |
| Three phones re-pair, group created with both members | PASS |
| Group message host -> both members | PASS |
| A vote reaches both members | PASS — "still-works" on all three |
| A member's answer reaches the host *and* the other member | PASS |
| An ordinary group message after all of it | PASS — `after-schema-17` relayed to the tablet |

Nothing about leaving a group was tested: the envelope, intake and UI are not built yet. The
`GroupDeparture` rules and the DAO are in, with unit tests only.

**A false alarm worth recording:** a vote appeared not to be created, and nothing was wrong --
rotating the phone and pressing Back had dropped the app to the home screen, so the taps went
nowhere. Check what is on screen before concluding a feature is broken.

## Device session 2026-12-28 (fourteenth) — leaving a group, on three phones (M6)

Group `exit-test`, hosted by the 7a with the Pixel 2 and the tablet. No schema change since the
thirteenth session, so the earlier `leave-test` group survived alongside it -- worth knowing
when a `group_concat` over `conversation_members` looks as if it has duplicates.

| Check | Result |
|---|---|
| The **host** is not offered "Leave group" | PASS — it has "Add people" and "Start a vote" only |
| A **member** is offered it, and not "Add people" | PASS |
| The confirmation says what survives | PASS — "What has been said stays on this phone. Only the group's host can add you back." |
| The leaver's composer is replaced | PASS — `You have left this group. You cannot write in it.` |
| The leaver is no longer offered leaving again | PASS |
| The **host** drops the leaver | PASS — members went from `[PU0ffeIURh, -mTIIXTMrX]` to `[-mTIIXTMrX]` |
| The **other member** is told, by the host | PASS — the tablet dropped `PU0ffeIURh`, and the Pixel 2 never sent the tablet anything |
| The leaver's own copy is marked | PASS — `leftAt = 1798475942589`, history intact |
| The host no longer sends to the leaver | PASS — `after-she-left` reached the tablet and not the Pixel 2 |

The third row from the bottom is the one only three phones can show: a departure reaching the
member who was never told directly. Two would have passed with the host doing nothing.

### Blocking a group member: narrower than first described

The defect found by probe earlier today -- `setBlocked` is a silent no-op for somebody who is
not a contact, which in a group is anybody you have never dialled -- is real, and the fix
(`ContactDao.block` creates the row) is in with an e2e test that fails without it.

**But the hardware did not reproduce it, and here is why.** Intake calls
`peerDirectory.remember(message.peerId, ...)` *before* the block check, and for a relayed group
message `message.peerId` is the **author**. So a member's first relayed message creates a
contact row for them, after which blocking works as it always did. All three phones had
exchanged messages long before this was checked, and every one of them had a row for every
other -- the tablet had one for the Pixel 2 without ever having dialled it.

So the defect bites in one window: blocking somebody in a group **before they have ever said
anything** -- you are added to a group, you look at who is in it, and you shut one of them out
pre-emptively. It then fails silently, which is the worst shape, and it is exactly the case the
simulated test covers (Bob blocks Alice before Alice speaks). My earlier description of it as
"broken in exactly the case that matters" was too strong.

## Device session 2026-12-28 (fifteenth) — a newcomer's backlog, schema 18 (M6)

Three phones: SevenB (Pixel 7a) hosting in Server Mode, Pixel 2 and tablet as clients. Schema 18
wiped all three, so this began from re-pairing. Group `ffa6a7d3` "joinclamp".

The question: a member added to a group that already has history gets **nothing from before they
joined** (decided today). The founding member must not lose anything to the same rule.

| Check | Result |
|---|---|
| The F0 tripwire is inert in a debug build | **PASS** — all three launched, no crash, no "F0 is not done" in logcat |
| Schema 18 on all three | PASS — `user_version` 18 |
| `conversation_members.joinedAt` on the host | **PASS** — founding member `PU0ffeIURh` = `0`, newcomer `-mTIIXTMrX` = `1798485836996` |
| Group of host + Pixel 2, two messages sent | PASS — both on the host and the Pixel 2 |
| The tablet is added to the group | PASS — it learns the group, and its thread reads **"No messages yet"** |
| The two pre-join messages on the tablet | **PASS — absent.** Zero occurrences of `SECRET` anywhere in its UI |
| A message sent after it joined | PASS — reaches the tablet |
| **The catch-up path, which is where the clamp lives** | **PASS** — see below |
| The founding member keeps its whole history | **PASS** — the Pixel 2 holds all four |

**The reconnect is the test that counts, and the add is not.** Adding somebody proves nothing by
itself: an invite carries no history anyway, so the newcomer's empty thread could have meant the
clamp worked *or* that nothing had been tried. So the tablet was disconnected, a message
(`WHILE-TABLET-AWAY`) was sent while it was away, and it reconnected — which is what asks the
host for a backlog through `Envelope.Sync`, the one path `GroupRelayDao.since` is on.

It came back with `WHILE-TABLET-AWAY` **and neither SECRET**. So the catch-up ran, fetched what
the tablet was owed, and withheld what predated it.

| Phone | Role | Messages held at the end |
|---|---|---|
| SevenB | host | all four |
| Pixel 2 | founding member | all four |
| Tablet | added later | `AFTER-tablet-joined`, `WHILE-TABLET-AWAY` |

The host's spool still held all four (`sentAt` 1798485762178, 1798485772342, 1798485884706 and
the fourth), and the tablet's join time 1798485836996 falls between the second and third. So the
host **had** the withheld messages and chose not to send them — this was not a delivery that
failed.

### Not a defect: stray messages during setup

Early in the session `vzz x x`, `xbx x` and `ahsbzv` appeared as messages. These were mine:
`input text` landing in a composer on a phone I thought was showing something else, because I
read a **stale** `uiautomator` dump — `cat /sdcard/u.xml` without re-running the dump first — and
twice pressed Back past the app's root onto the home screen. Nothing to fix in the app. The
lesson is the one the thirteenth session already recorded in weaker form: a screenshot is the
instrument, a dump is a convenience, and `cat`ting the dump file is not the same as taking one.

## iOS simulator session 2026-12-28 — export and import (M5) had never worked on iOS

On a Mac again, the iOS unit tests ran for the first time since M5: **21 of 533 failed**, all in
the three backup test classes. Reading the iOS half of M5 then turned up three more faults behind
the first. Simulators only (iPhone 17 Pro, iPad Pro 11); nothing here has run on an iPhone or iPad.

### #45 — every export and import failed on iOS: FIXED

**Where:** `BackupCrypto.deriveKey`, `shared/build.gradle.kts`.

**Root cause:** the key comes from PBKDF2, and `cryptography-kotlin`'s CryptoKit provider has
none ("Algorithm not found"). Decision M5-1 took it for granted on both platforms. It compiles
either way, and on Linux the iOS test task is skipped, so nothing said so. An import would have
thrown out of its coroutine as well: `BackupViewModel.import` caught nothing.

**Fix:** `cryptography-provider-apple` (CommonCrypto) beside the CryptoKit provider. The library
combines them in priority order, CryptoKit first, so nothing else changes provider. The file
format is unchanged. A failing import is now reported.

**Re-verified:** all iOS unit tests pass. `BackupCryptoTest` holds both platforms to the same
known answers, a non-ASCII passphrase included. No file has been carried between two phones yet.

### #46 — a cancelled share counted as an export, and unlocked deleting the key: FIXED

**Where:** `FileExchange.ios.kt`.

**Root cause:** the saver reported success as soon as the share sheet was on screen, on the belief
that the sheet does not tell. "Remove this identity from this phone" is offered on the strength of
that, so cancelling and then accepting the offer would have destroyed the only copy of the key.
Hidden by #45 until now.

**Fix:** `completionWithItemsHandler`; only a completed share counts. "Copy" is not offered, since
a pasteboard is not a place to keep the only copy.

**Re-verified:** `testExportAndRemoveIdentity`: no offer after cancelling, an offer after saving.

### #47 — the share sheet had no anchor on an iPad: FIXED

**Where:** `FileExchange.ios.kt`. On an iPad the sheet is a popover, and UIKit throws when it has
neither a source view nor a bar button. Found by reading, hidden by #45, never seen to crash.

**Fix:** anchored to the middle of the presenting view, without an arrow.

**Re-verified:** the same UI test on the iPad simulator.

### #48 — after an import or a removal, iOS went on as the old identity: FIXED

**Where:** `BackupViewModel`, `BackupScreen`, `App`.

**Root cause:** #29's fix relied on a restart, and iOS has none to offer. The screen asked the
person to close the app, but "Back" still worked (and on an iPad the list never left), the server
and the client's link stayed up, and a message arriving would have been filed for the old identity.

**Fix:** `RunningIdentity`, on both platforms. Bluetooth stops before the stores are touched and
again after, and `App` then shows only `StartOverScreen`. A reply typed into a leftover
notification is refused.

**Re-verified:** unit tests, and the UI test: no way back, and a relaunch starts fresh.
