# Bluechat-KMP — Roadmap to a Standard Chat Application

**Started:** 2026-11-17 on `dev` (at `8f85e6a`) · **Last updated:** 2026-12-28, `m3-identity-keys`
(`dev` was merged into `main` on 2026-11-18; documentation re-checked against the code on
2026-12-18 and again on 2026-12-28)

**Branches:** `dev` and `m3-identity-keys` are the same commit and both are pushed; they have
been kept in step since M4 began. Between them they carry M2, M3, F1, E4, the Bluetooth error
pass, the iOS work, M5, the whole of M4 and M6 step 1. **M4 is complete and M6 step 1 is done,
both verified on three phones** — see `device-test-findings.md`, sessions five to twelve.
F2 (iOS on a device) has not run. On 2026-12-28 the unit tests, M4 and M6 included, ran on the iOS
simulator for the first time since M5; they found M5 broken there (#45–#48, fixed).

**Done so far:** Phase A, E1, the Phase 9 merge (D1–D4 mostly, E2, part of E5), B1, B3, B4,
B2, C1, C2, C3, C5, E4, B5, the code side of F2 (2026-12-02), the code side of M1 and
connect-from-a-disconnected-chat (2026-12-04); on 2026-12-07, in code only: iOS server state
restoration and the unread badge (F2), and the
Bluetooth error pass (see Deferred), and **F1, end-to-end encryption of each link**
(`design-f1-encryption.md`; unit-tested on both crypto providers, and exercised on phones in
every session since, though never tested as its own subject -- see F1), and
E4's direct reply from a notification; on 2026-12-26, the
`conversations` capability and the topic guard (D9, code only), E4's reply from a notification
**device-verified** in both roles, reconnect by identity, and defects #23 and #25; on
2026-12-27, M5 (export and import, §6.3 included) and M4 §4.3–§4.6, both verified on phones;
on **2026-12-28, the rest of M4** (adding people to a group) **and M6 step 1** (yes/no votes),
each verified on three phones, with defect #44 found and fixed there.

**#15 and #16 are both fixed and device-verified** (`device-test-findings.md`). #15
(server→client messaging broken because the GATT server never receives `onMtuChanged`) was
fixed and re-verified on 2026-11-19, carried into `PeripheralServerCore` on 2026-12-02 and
re-verified again on 2026-12-03. #16 (a disconnect/reconnect leaving a link both ends report
as up with nothing crossing) was fixed on 2026-12-02 and **re-verified on two phones on
2026-12-03**, all three of its causes exercised, including the second-connect-on-a-live-link
path. The same run verified the `PeripheralServerCore` move, the outbox, read receipts and
the server marking a send `Failed` when the client is gone.

That run found three new defects, **all three fixed and verified on two phones the same day**.
**#17** — the server never recovered from a Bluetooth off/on cycle and kept claiming
"Advertising" with a client connected, the mirror image of #16 — is fixed:
`AndroidBlePeripheralServer` now watches the adapter state, the callback CoreBluetooth already
gives iOS. **#18** — a fast reconnect could frame a whole link at the 23-byte default, because
we read the negotiated MTU from kable state written *after* the call we await returns — is
fixed by using what `requestMtu` returns, and verified over 22 rapid reconnects, all at the
full frame size. **#19** — on the server phone a Chats row opened the client-role chat whenever
the client was not connected at that instant, and anything typed there queued forever — is
fixed by recording which role last reached a peer on its contact instead of inferring it from
who is connected, and verified with a `Failed` (not `Queued`) send to an absent client.

**Robustness batch (2026-12-02, merged into `dev` 2026-12-03):** no crash when the Android 14+ session
service would start without a Bluetooth permission; distinct, actionable messages for Bluetooth
off / not allowed / unsupported (iOS server and both clients), and one `CBPeripheralManager`
per iOS server instead of a new one per start; group messages that reached nobody are Failed;
background errors (message intake, server, client) show as a dismissible banner on the chat
list; `isDebugBuild` for common code (see F0). Three follow-ups on merging: a successful
auto-reconnect clears the client's error (it outlived the reconnect in the banner), scan
failures are logged raw (`Bluechat/Central`), and both servers use the same Bluetooth-off
wording. Tested by unit, e2e and iOS UI tests only: **none of it has run on a phone.**

**UI: theme, accessibility, components, iPad (2026-12-03, branch `ui-a11y-theme`):** light and
dark colour schemes complete for every Material 3 role, with bubble, status, star and warning
colours of our own, all checked for WCAG contrast by `ThemeContrastTest` (4.5:1 text, 3:1
graphics); the brand hues stay. Material icons replace the emoji. Screen-reader support: every
icon button named, a message bubble read as one sentence ("You, 10:42: Hello. Read."), status
never by colour alone, headings, live regions for banners, row menus also offered as custom
actions, radio/switch rows as single controls. Screens are split into the components they
show (`ChatTopBar`, `MessageList`, `MessageComposer`, `ConversationRow`, `ContactRow`, …;
shared ones in `presentation/components/`). From 700 dp wide (iPad, tablets, landscape) the
chat list stays on the left and everything opens beside it; the iPad app now allows Split
View and Slide Over. Verified by unit tests (170) and the iOS UI tests on the iPhone
simulator, and by looking at it on the iPad simulator; not on a device.

**Two-phone re-test done (2026-12-04).** The robustness batch and the UI/theme/a11y batch
were re-tested on the Pixel 7a and Pixel 2 against `289b4e4`: **every box passes**, including
the regression check for #15–#19. The same run verified **#16's 5 s write deadline on hardware
for the first time** — switching the server's radio off never tested it, because the stack
reports a prompt disconnect; freezing the server's app process with `kill -STOP` leaves the
link up and the write unanswered. The method and the full results are in
`device-test-findings.md`.

It found two new defects, **both fixed and verified on two phones the same day**: **#20**, a
dismissed banner was suppressed for the life of the ViewModel because `dismissedError` was
never reset when the error cleared, so "Bluetooth is off" could never be shown twice; and
**#21**, a scan error stayed on screen after its cause was fixed, because nothing cleared
`_lastError` when the adapter or Location came back. Both were the same root — nothing retired
an error when its cause went away — and both now do: a dismissal lapses with its error, and
the scan retries every 10 s while held, so a working scan clears the banner. Also recorded:
the deadline can report a **false `Failed`** for a message the peer actually received, which
D2 tap-to-retry must handle with de-duplication on `messageUuid`.

**M1 — CODE DONE (2026-12-04), not device-verified.**
- **Protocol and capabilities:** each profile now carries `protocol` and `capabilities`, which
  are stored on the contact (`Contact.protocol`, `Contact.supports`) so a sender can decide
  while the peer is offline. A profile from an older build reads as `PeerProtocol.LEGACY`. This
  build announces version 1 and, since 2026-12-26, `sealed` (F1) and `conversations` (M2).
- **Name before connecting:** a server's display name is now advertised. An Android server puts
  it in the scan response as service data under our own UUID (12 bytes of UTF-8, cut at a
  character boundary); an iOS server sends it as its local name. The picker shows a device you
  have never met by that name instead of a cached Bluetooth name or a MAC address, and a rename
  re-advertises at once.
- Schema version 10. Tested by unit tests, the e2e suite and the iOS UI tests; the
  advertisement itself needs a phone.

**M2 — CODE DONE (2026-12-07, branch `m2-conversation-ids`, not merged).**
- **Storage:** messages and the outbox are keyed on `conversationId` (it was called
  `deviceId`, though it had long held a peer id), and messages record their `senderId`.
  Conversations have a kind (`Direct`, `Topic`, `Group`), a title and an owner, and a topic's
  other member is in `conversation_members`. Schema version 11.
- **Wire:** `Envelope.Text` has an optional `conversationId`. It is left out entirely for a
  direct message, so direct messages are byte-identical to what older builds send.
- **Intake:** an unknown id opens a topic, with the sender as owner and member. A known topic
  accepts only its members. Topics are not mirrored into the server's group thread.
- **Screens:** a topic opens its person's chat screen with `?topic=`, and messages written
  there go out with its id. Direct chats and the group are unchanged.
- **Deliberately not done yet:**
  - Nothing in the UI creates a topic; that comes in M4. Only a topic a peer opens with us
    exists on this build, and the chat screen answers it.
  - ~~The `conversations` capability is not announced.~~ **Reversed on 2026-12-26 (D9).** The
    deferral was recorded as deliberate — "no peer sends this build a topic before it can show
    one" — but it had the rule backwards: M2 step 3 taught this build to *receive* and answer a
    topic, and the rule is to announce a capability in the same change that does so. Until it
    was announced, a correctly written peer would refuse to open a topic with us, and two M2
    phones could not use the feature at all. `conversations` is now in `CAPABILITIES`, and a
    topic is refused for a peer without it in `createTopic` and in `MessageSender`.
  - The two chat ViewModels are not merged. The client chat is opened from the picker by
    Bluetooth address, before the peer's id is known, so the merge would be a risky
    refactor with nothing to show until M4.
- **Tested:** unit tests (205), including an e2e topic between two simulated phones, and the
  iOS UI tests. Nothing in M2 changes what a phone sends for a direct chat.

**M3 — CODE DONE (2026-12-07, branch `m3-identity-keys`, on top of M2, not merged).**
- **Identity:** each install has an Ed25519 key pair, made on first launch; the peer id *is*
  the public key (D2). The private key is in the Android Keystore (wrapped, AES-GCM) or the
  iOS Keychain (this device only).
- **Handshake:** on every link both sides send a `Hello` with a fresh nonce and answer with a
  profile signed over the other's nonce (`LinkGate`, in the server core, the Kable client and
  the simulator). Nothing else passes before it, and afterwards only messages in the peer's
  own name: the envelope's `senderId` is no longer simply believed.
- **Older builds (D4):** let in until F0 under their UUID id, shown as "Unverified". A key id
  is only ever accepted with a valid signature.
- **Screens:** Contacts → menu → "Compare keys" shows both fingerprints to compare side by side.
- **Library (D6):** `cryptography-kotlin` 0.6.0. It needs Kotlin 2.3, so the project moved to
  Kotlin 2.3.21 and KSP 2.3.15; kable keeps its own Kotlin 2.2.21.
- Schema version 12 (no table changed; wipes contacts keyed on pre-M3 ids).
- **Tested:** unit tests (237), with the two-phone e2e suite now running the real handshake, and the iOS UI tests in demo mode.
- **Follow-ups (2026-12-07):** own key in Settings, "Verified"/"Unverified" in the chat's top
  bar, and the namesake hint in Contacts (design §5.5).
  Since 2026-12-07 the unit tests (240, with the RFC 8032 Ed25519 vectors) also run on the iOS
  simulator (`./gradlew :shared:iosSimulatorArm64Test`), so the handshake is tested against
  CryptoKit as well as BouncyCastle: both derive the RFC's public keys and accept its
  signatures. CryptoKit's own signatures are randomized (hedged), so they never match the RFC's
  bytes; they verify all the same.
  Not on a phone: whether the handshake's extra round trip slows a connect, and the
  Keystore/Keychain stores themselves (no unit test reaches them).
  That iOS run needs a Mac. On this Linux machine `iosSimulatorArm64Test` is SKIPPED and still
  reports BUILD SUCCESSFUL (2026-12-26), so the CryptoKit side has not been re-run since
  2026-12-07 and nothing here will say so. `compileTestKotlinIosSimulatorArm64` is the part
  that does work on Linux, and it is worth running after adding a test.

**Connect from a disconnected client chat — DONE and device-verified (2026-12-04).** The
client chat used to offer only "Disconnect", a no-op on a dead link, and anything typed sat in
the outbox until the user reconnected from another screen. The top bar now follows the
connection state (Disconnect only while there is a link of ours to drop, a back arrow
otherwise) and an `OfflineNotice` above the composer names what is queued and offers
**Connect**, which re-arms auto-reconnect after its five attempts have run out. Two defects
found while verifying it were fixed the same day: Connect dialled the *conversation* id rather
than the contact's `lastTransportId`, so every attempt failed with "Device is no longer in
range"; and nothing retired that error when a link did come up (the third sighting of #20/#21's
root in one day — more evidence for the whole-pass rethink in Deferred). Three clean
disconnect/Connect cycles on the Pixel 2; the iOS UI tests that tap "Disconnect" have not been
run since.

**Next: verify M1 on two phones**, mainly the advertised name in the picker. Check it in both
directions, and after a rename while the server is advertising. Then M2. Decisions D1–D3 were
made on 2026-12-04:
- **D1:** topic chats with the same person are in.
- **D2:** the peer id is the public key itself.
- **D3:** the host holds group messages for offline members.

D4 (unverified old builds allowed until F0) and D6 (`cryptography-kotlin`) followed on
2026-12-07. See §10 of `design-identity-conversations.md`; D5 and D7 are still open. **F2 on an iPhone/iPad** remains the first
run of this code on Apple hardware and covers the iOS half of the batch. Carried forward: the
central gives up after five reconnect attempts, so an outage longer than ~2 minutes still needs
a manual reconnect once the server is back (#17).

For the architecture as it stands, see [`plan.md`](plan.md), Part 1.

**Proposed next phase (design only, 2026-12-03):**
[`design-identity-conversations.md`](design-identity-conversations.md) covers:
- protocol versions and capabilities;
- conversation ids of their own (several chats per person, several groups, relayed through
  the host);
- identity as a key pair with a signed handshake;
- moving to a new phone;
- the base for votes, estimation and games.

It is ordered as steps M1–M6, all before F0. Seven decisions are open (its §10).

**Starting point:** BLE messaging works end to end on Android — discovery, connect, both
directions, group broadcast, notifications and persistence (see
[`device-test-findings.md`](device-test-findings.md)). What exists is a working BLE transport
demo. This document lists what stands between that and an application people would recognise
as a chat app.

---

## Known blocker — RESOLVED in Phase A

> **Update 2026-11-17:** fixed and measured. The MTU is now negotiated to 517 and payloads are
> framed, so messages are no longer capped. Verified on device: a 330-character message
> client→server and a 720-character message server→client (the latter genuinely multi-frame)
> both arrived intact. The original diagnosis follows.

**There is no MTU negotiation and no chunking anywhere in the codebase.** A grep for
`mtu|chunk|requestMtu` across `shared/src` returns nothing. The default ATT MTU is 23, which
leaves **20 usable bytes per write/notify**.

Every message used in testing so far has been under 20 characters ("DroppedMsgTest",
"ServerReplyOK", "MsgFromPixel2"), so this path has never actually been exercised. An attempt
to confirm the failure mode with a 60-character message did not complete, so the exact
behaviour (truncation vs. rejection) is **unconfirmed** — but the absence of any framing code
is certain.

Assume a ~20-character message ceiling until proven otherwise. This is the single largest gap
between the current state and a usable chat app, and it is addressed by task A2 below.

---

## Phase A — Foundations — DONE

Everything else depends on these. They are one protocol change and should be done together:
retrofitting them later means a second schema and wire-format migration.

**Delivered.** `data/protocol/` holds the framing (`Frame`, `Reassembler`) and the wire
envelope (`Envelope`, `ProtocolCodec`), covered by 17 unit tests — the project's first. A
`peers` table plus `PeerDirectory` keeps the stable-identity mapping, added by migration
v2→v3. Both BLE roles negotiate the MTU and chunk accordingly, and both announce their
identity as soon as the peer can actually hear it.

### A1. Stable peer identity — done

Conversations are currently keyed on the transport address — MAC on Android, an opaque UUID on
iOS. That identity is wrong in three distinct ways:

- it changes under Android's Bluetooth address randomisation,
- it cannot be correlated across platforms, so an Android and an iOS peer can never recognise
  each other,
- the same person reappears as a brand-new "device", fragmenting their history.

Generate a per-install UUID, exchange it on connect over a dedicated characteristic (the
blueprint profile already reserves `CHARACTERISTIC_VERSION_UUID` and `DESCRIPTOR_*_UUID`), and
key all persistence on that instead of on the address.

### A2. MTU negotiation and message framing — done

Request a larger MTU on connect, then chunk any payload above the negotiated size:

- frame header carrying `{messageId, seq, total}`,
- reassembly buffer keyed by `messageId`,
- timeout and discard for incomplete sets.

Note that `decodeToString()` applied to an arbitrary chunk boundary will corrupt multi-byte
UTF-8. Reassemble the bytes first, decode once at the end.

### A3. A real wire envelope — done

The payload currently *is* the message text — there is nowhere to put anything else. Introduce
an envelope serialized with kotlinx.serialization:

```
type      text | receipt | typing | profile | ack
messageId UUID
timestamp epoch millis
senderId  stable peer id from A1
body      type-dependent
```

This is what makes receipts, typing indicators, profile exchange and de-duplication possible.
A3 gates most of Phase D.

---

## Phase B — Contacts

| # | Task | Notes |
|---|------|-------|
| B1 | `Contact` entity + Room table | **DONE (2026-11-17).** `contacts` (schema v7) is the Phase A `peers` table grown up; `favorite_devices` is gone, absorbed rather than kept alongside. |
| B2 | Add-contact flow | **DONE by B1 (confirmed 2026-11-18).** Every peer becomes a contact on its first exchange (`PeerDirectory.remember` upserts on profile or message), and tapping a discovered device in the picker connects, which is that exchange. A stranger cannot be added *without* connecting, because a contact is keyed on the id the peer announces on connect. Considered and not chosen: an "Add" action that connects only to save, and a split between peers met and contacts saved. |
| B3 | Contacts screen | **DONE (2026-11-18).** List, search, rename, favourite, block, delete. Reached from the chat list. |
| B4 | Profile exchange | **DONE (2026-11-18).** The wire half already existed; B4 removed the adapter-name hijack that it made unnecessary (defect #7). |
| B5 | Presence | **DONE (2026-11-18).** `PresenceTracker` gives each contact `Connected` (a live link in either role), `Nearby` (advertising, seen in the last 30 s) or `NotNearby`. Chat list rows show a dot; contacts show "Connected", "Nearby" or "Last seen …". See below. |

Phase 9 (merged) delivered a `favorite_devices` table with a star control and a Favourites
section on the device list. That was not B1: it keyed on the **transport address**, not the
stable peer id from A1, so a favourite did not survive address randomisation. B1 absorbed it
rather than leaving it alongside -- there is now one row per identity and no second table.

**What B1 changed, beyond the table.**

- Two name columns, not one. `announcedName` is what the peer *claims* (arrives over the air,
  untrusted); `nickname` is what *we* call them locally and always wins. The resolved name is
  computed in the domain model, never stored, so a third copy cannot go stale. B4 then becomes
  pure wiring: it fills `announcedName` and touches nothing else.
- `ContactDao.touch` is an explicit `ON CONFLICT DO UPDATE` rather than `@Upsert` with an
  entity. An entity upsert would reconstruct `nickname`, `isFavourite` and `isBlocked` from
  packet data and clobber the columns the *user* owns, and the previous read-then-write had a
  window in which a favourite toggled between the two halves was lost.
- `isBlocked` is enforced in `IncomingMessageCoordinator`, the one process-wide inbound entry
  point: a blocked contact's message is not stored and raises no notification. The flag is real
  rather than decorative, even though B3 has yet to expose a way to set it.
- **A star is only offered for a device we have already met.** A favourite stored against a
  stranger would have nothing stable to attach to, which is the original defect. Strangers get
  no star; the affordance appears once an identity has been announced. Verified on device.

No migration was written: the version was bumped 6 -> 7 and the database recreated empty.

**B4 turned out to be mostly already built.** Both roles were already exchanging an
`Envelope.Profile` on connect, and B1 had already split the claimed name from the local
nickname. What remained was the consequence: the app no longer needs the advertisement to carry
an identity, so it stopped hijacking the **system-wide Bluetooth adapter name** — defect #7.

That hijack set `bluetoothAdapter.name`, the name the phone shows in car head units and every
other device's pairing list, to this app's display name, restoring it on stop. If the process
died while advertising, it was never restored at all. It is gone: the scan response now carries
the phone's own name, unmodified, and identity travels over GATT where it belongs.

Two consequences worth recording:

- The advertised name is now the user's, so it can be any length. Rather than refuse to
  advertise when it does not fit the 31-byte scan response, the server retries without the
  name; a peer learns who we are on connect anyway.
- Scanning preferred the OS's **cached** name for an address over the one being broadcast right
  now. That was invisible while we controlled the adapter name, and became wrong the moment we
  stopped: a server advertising "Pixel 2" still listed as "Bluechat" on a phone that had seen
  the old build. The scan record now wins, with the cache as fallback.

**What B5 changed, beyond the indicator.**

- **The scan is shared, with holders.** Presence is only useful with fresh scan results, so
  the chat list and the contacts screen now scan while they are on screen. That collided with
  the existing users of the one scanner: auto-reconnect called `startScan()`/`stopScan()` and
  could stop the picker's scan, and vice versa. `BleController.setScanHold(holder, active)`
  replaces that: the scan runs while any holder wants it and stops 2 s after the last one lets
  go, so moving between two scanning screens does not restart it (Android silently stops
  delivering results to an app that starts more than 5 scans in 30 s). Nothing scans in the
  background on presence's behalf: the screens release their hold when paused.
- **Scan results age out** (`BleDevice.lastSeenAt`, 30 s window) instead of being cleared on
  every start. That closes **defect #12**: a peer that stopped advertising leaves the picker.
- **Known limit:** contacts are matched to scan results by the address they were last reached
  at. A peer whose address rotated shows as not nearby until the next connection records the
  new address. Fixing that needs the peer id (or a hash of it) in the advertisement, which
  the 31-byte budget makes a protocol change of its own.

Verified: unit tests (`PresenceTrackerTest`, scan-hold and group-presence tests), Android
build, iOS compile. Not yet verified on a phone.

---

## Phase C — Conversations

| # | Task | Notes |
|---|------|-------|
| C1 | `Conversation` entity | **DONE (2026-11-18).** Schema v8. Holds *only* pinned/muted/archived; `lastMessageAt`, preview and `unreadCount` are derived, not stored. |
| C2 | **Chat list becomes the home screen** | **DONE (2026-11-18).** `startDestination` is `"conversations"`; the scanner is now a "New chat" picker. |
| C3 | Unread tracking | **DONE (2026-11-18).** Badge counts and per-row unread shipped with C1. C3 added **server-side read receipts** (`BlePeripheralServer.sendReadReceipt`): the server chat screen acknowledges a client's messages while it is on screen, so the client's own messages now reach `Read` too. Both sides now send receipts only while the chat is *visible* (resumed). Before, the client sent them whenever its ViewModel existed, including with the app in the background. Not covered: the server's Group Chat sends no receipts, since a mirrored message does not record which client sent it. Verified by unit tests (`ServerChatViewModelTest`); not yet on a phone. |
| C4 | Pagination | `ChatMessageDao` returns the entire history as one `Flow<List<…>>` into a `LazyColumn`. Fine at 3 messages, not at 3,000. Room `PagingSource` + Paging 3. |
| C5 | Delete conversation / clear history | **DONE (2026-11-18).** Long-press a chat → Delete. One transaction over messages, outbox and flags. |

---

## Phase D — Message features

- **D1. Delivery and read receipts.** **MOSTLY DONE** (Phase 9, merged). `DeliveryStatus` now
  carries `Queued`/`Delivered`/`Read`, and receipts ride the framed protocol as
  `Envelope.ReadReceipt`. Verified round trip: a message the server sent shows `Read` with
  `readAt` set once the client has it on screen. Since C3 the server acknowledges too, so
  receipts flow both ways. Still missing: `Delivered` is never set (only `Sent` then `Read`).
- **D2. Outbox and retry.** **DONE** (Phase 9, merged). `pending_messages` plus
  `MessageQueueRepository`; the queue drains on reconnect. No tap-to-retry yet.
- **D3. Day separators, message grouping, proper time formatting.** **DONE** (Phase 9, merged)
  for separators and relative times; grouping is still outstanding.
- **D4. Typing indicator.** **DONE** (Phase 9, merged) as `Envelope.Typing`. Client-to-server
  only, and deliberately never persisted. Not wired into the server's chat screens.
- **D5. Long-press actions** — copy, delete, reply-quote.
- **D6. Image attachments** with chunked transfer and progress. Scope this carefully: BLE
  throughput is roughly 1–10 KB/s, so a photo takes tens of seconds. The `BluetoothLEChat`
  project in this repo solved exactly this by negotiating over BLE and switching to RFCOMM for
  bulk transfer; that pattern is worth copying rather than reinventing.

---

## Phase E — Lifecycle

This is what makes the app *feel* like a chat app rather than a demo.

- **E1. Foreground service** owning the GATT server and active connections. **DONE
  (2026-11-17).** `BluechatService` (`composeApp/androidMain/service/`) runs with
  `foregroundServiceType="connectedDevice"` for as long as a session is live, driven by the
  new `BleSessionMonitor` in `commonMain`. The service owns no BLE state: it watches one
  folded `StateFlow`, mirrors it into an ongoing notification, and stops itself the moment the
  session goes idle. Leaving the Server Mode screen no longer stops the server.
- **E2. Auto-reconnect to known contacts.** **MOSTLY DONE** (Phase 9, merged). Five attempts on
  an exponential backoff, re-scanning when the advertisement has gone stale, draining the
  outbox on success. The merge added MTU renegotiation and a re-announced identity on
  reconnect, without which every later message silently fell back to 20-byte frames. Still
  client-initiated only: there is no background scan when the app is not already connected.
- **E3. Simultaneous central + peripheral.** Currently a mode switch — one phone must be
  explicitly told to be "Server Mode". A standard chat app is both roles at once, so any two
  installs simply talk. This is a genuine architectural change and should be decided early,
  because Phases B and C assume symmetry.
- **E4. Notification fixes.** **DONE (2026-11-18; direct reply 2026-12-07, not device-verified).** Previously every
  message spawned its own notification (`notificationId++`) with no `contentIntent`, so tapping
  one did nothing. Now:
  - one `MessagingStyle` notification per conversation, posted under the conversation id as tag.
    Earlier messages are read back from the notification that is showing, so the notifier keeps
    no state;
  - tapping opens that conversation: `MainActivity` → `ConversationDeepLinks` → back to the chat
    list → its own click handler, so the client/server screen choice (C2) is reused, not copied;
  - no notification for the conversation on screen, and opening one clears its notification
    (`ConversationVisibility`, driven by the chat screens' resume/pause);
  - muted conversations (C1 flag) no longer notify. The flag was stored but ignored;
  - `MessageNotifier` is an interface now (was `expect class`), so `IncomingMessageCoordinator`
    finally has tests (7, plus 2 for visibility);
  - iOS: notifications grouped per conversation (`threadIdentifier`) and cleared on open, and
    the app now **asks for notification permission**. It never did, so iOS could not show any.

  **Direct reply (2026-12-07):** sending moved out of the three chat ViewModels into
  `MessageSender` (a single), which also serves `NotificationReplies`. A reply resolves its
  route as the chat list does (`peerReachedAsServer`, defect #19), so it goes as client, as
  server, or to the group. A client not connected to that peer queues it; the outbox still
  drains only when that chat is next connected. Android: a Reply action (`RemoteInput`,
  `NotificationReplyReceiver`); the reply is added to the notification as ours, marked if it
  did not go. iOS: a text-input action in the `message` category; a reply that did not go is
  followed by a short notification. Tested in the two-phone suite (6 cases); the platform
  halves (the actions, the receiver, the iOS delegate) build, but have not been tried on a
  device or a simulator yet. iOS tap-to-open was done in F2.
  Verified: unit tests, Android build, iOS simulator build and launch. Not yet verified on a
  phone.
- **E5. Connection-state UX** — **PARTLY DONE** (Phase 9, merged): a reconnecting banner and a
  signal-strength indicator driven by RSSI polling. A disconnected client chat now says so and
  offers **Connect** (2026-12-04, device-verified). Still missing an in-app view of session
  state, which matters because Android 14+ lets the user swipe the foreground-service
  notification away (see the test findings).

---

## Phase F — Hardening

- **F0. Database durability.** Migrations, a schema snapshot per version, populated `.db`
  fixtures, and a build-variant split so the destructive wipe is debug-only. **Still starts when
  release builds start — not before** (2026-11-17, reaffirmed 2026-12-28). Full description
  under *F0 — database durability* in Decisions.
  **The tripwire is in, and only the tripwire** (2026-12-28): `createDatabase` refuses to open
  the database at all in a non-debug build, naming F0. Nothing changes today -- there is no
  release configuration -- and the reason the rest waits is that it is not merely early but
  *valueless*: a migration from 16 to 17 can only run on a device that was once on 16, and none
  outside the three test phones ever will be. The schema moved 15 -> 16 -> 17 in two days.
  What could not safely wait was remembering, since "before release" is not a date, so the
  deferral is now enforced rather than noted in a TODO.

- **F1. Trust and encryption.** The GATT service is unauthenticated: any app that knows the
  service UUID can connect and write into a conversation. A pairing handshake plus end-to-end
  encryption (X25519 + ChaCha20-Poly1305) is table stakes before this carries real
  conversations.
  **CODE DONE (2026-12-07). Exercised on hardware ever since, though never the subject of a
  test of its own.** The claim "not device-verified" stood here far too long: once two F1 builds
  are talking, `LinkGate.admit` refuses plaintext on a sealed link, and both sides seal
  everything after the handshake -- so if sealing were broken between two such builds, nothing
  would cross at all. Messages have crossed in every device session since, three phones
  included, which means the seal/open path ran each time. What has *not* been done is a test
  aimed at F1 itself: no capture confirming the bytes on the air are ciphertext, no downgrade
  attempt by a real peer, and the replay window is unit-tested only. The chat's "Encrypted"
  badge is not the evidence -- it follows the contact's announced capability, and is shown only
  while connected precisely because of that (see `PeerIdentity`). The handshake half was M3. F1 adds an
  ephemeral X25519 key to each `Hello`, signs both keys into the profiles (transcript v2),
  derives two directional keys with HKDF-SHA256, and seals everything after the handshake as
  `Envelope.Sealed` (ChaCha20-Poly1305, a 64-wide replay window). Capability `sealed`; a
  peer that announces it without sending a key is refused as a downgrade. Sends now wait for
  *both* profiles, since the keys are trusted only then. The chat's top bar says "Encrypted".
  iOS state restoration keeps a resumed link's keys in `LinkMemory`, in the Keychain, while the
  link lives. A review pass fixed a replayed profile resetting the replay window (design §5c). Tested: RFC 7748 and RFC 8439 vectors on
  BouncyCastle and CryptoKit, gate and transport tests, the two-phone e2e suite sealed end to
  end. Design: `design-f1-encryption.md`.
- **F2. iOS parity.** Run the same two-device matrix cross-platform, add Info.plist usage
  strings, enable BLE background modes.
  **CODE DONE (2026-12-02), not device-verified.** From an iOS gap scan:
  - Database moved from the container root (`NSHomeDirectory()`, not writable on a device)
    to `Library/Application Support`.
  - `IosBlePeripheralServer`: frames refused by a full CoreBluetooth transmit queue
    (`updateValue` → `false`) were dropped, losing the tail of multi-frame messages. They
    now queue and drain on `peripheralManagerIsReadyToUpdateSubscribers`. Clients are
    forgotten on unsubscribe (CoreBluetooth's only disconnect signal for a peripheral) and
    when Bluetooth turns off; before, they stayed "connected" forever. All CoreBluetooth
    and server state is now confined to the main thread.
  - iOS `isSameDay` compared day-of-*month*, so 5 Jan and 5 Feb lost their chat date
    separator. Now `NSCalendar.isDate(_:inSameDayAs:)`.
  - `UIBackgroundModes` `bluetooth-central` + `bluetooth-peripheral` added. Not done: state
    restoration (relaunch after the OS terminates the app). While backgrounded, iOS moves
    the advertised service UUID to the overflow area, which Android scanners filtering on
    that UUID cannot see — expect a backgrounded iOS server to be invisible to Android.
  - `UNUserNotificationCenterDelegate` in `IosMessageNotifier`: banners also show while the
    app is open, and a tap opens the conversation via `ConversationDeepLinks`.
  **2026-12-07, code done, not device-verified:**
  - **State restoration, server side.** The peripheral manager has a restore identifier, so
    iOS keeps a running server's connections when it terminates the app in the background and
    relaunches the app for the next write. `AppDelegate` passes the launch option to
    `IosBlePeripheralServer.onAppLaunch`, which recreates the manager during launch;
    `willRestoreState` takes back the published service and the subscribed centrals. Those
    links do not shake hands again, so the core remembers finished handshakes
    (`LinkMemory`, `NSUserDefaults`) and `resumeClients` takes up the ones CoreBluetooth
    carried over, the rest are forgotten. An ordinary launch clears the memory. Tests:
    `PeripheralServerCoreTest` (relaunch cases).
  - **Not the central side.** kable can restore its `CBCentralManager`, but its
    `willRestoreState` is a no-op and the relaunched process has no `Peripheral` for the link,
    so the notification that woke the app would be lost, and a lost message the server
    reported sent is worse than a dropped link. Needs a kable change (or a newer kable); until
    then a terminated iOS central loses its link and the Android server sees it go.
  - **Badge count.** `IosAppBadge` sets the icon badge to the total unread count
    (`observeTotalUnread`, the chat list's number), following the database, so it also counts
    messages stored while the app runs in the background.
  Still open on iOS: the two-device matrix, central-side restoration. Bluetooth-state errors
  ("not allowed" vs "off") come from `IosBluetoothRadio` since the error pass (2026-12-07). The iPad layout is done
  (two panes, Split View; 2026-12-03).
  2026-12-07: the iOS `bleLog` passed Kotlin strings to `NSLog`'s `%@` through C varargs, which
  crashed the process (SIGSEGV) whenever it logged; it now logs one preformatted string. Found
  by the first run of the unit tests on the iOS simulator; the app may have hit it too.
- **F3. Tests.** **PARTLY DONE (2026-12-02, counts re-checked 2026-12-28).**
  **542 tests in 49 files**, all passing: 45 files in `shared/src/commonTest` and 4 of
  Robolectric DAO tests in `shared/src/androidUnitTest`, which are the only ones that open a
  real Room database and run the real SQL. Run with
  `./gradlew :shared:testDebugUnitTest`: the protocol (framing, reassembly, envelope codec),
  `ChatRepositoryImpl`, `Contact`, `IncomingMessageCoordinator`, `PresenceTracker`,
  `ConversationVisibility`, the client inbound stream (`InboundMessagesTest`), the server
  logic shared by Android and iOS (`PeripheralServerCoreTest`), and the Chat,
  Contacts, Conversations, Device and ServerChat ViewModels. They use hand-written fakes,
  kotlinx-coroutines-test and Turbine.
  **End-to-end over a simulated link (2026-12-02):** `e2e/TwoPhoneConversationTest` runs two
  or three complete app stacks against each other over `data/ble/simulated/SimulatedBle.kt` (commonMain), with the
  production coordinator, repositories (over in-memory DAOs that mirror the SQL), ViewModels
  and wire format. It covers delivery and identity, long multi-frame messages both ways, read
  receipts, notifications (on-screen, muted, blocked), the outbox, disconnects and the group
  thread: most of what was otherwise checkable only on two phones. Not covered: the radio,
  the OS Bluetooth stacks, MTU negotiation, scanning and auto-reconnect (see the header of
  `SimulatedBle.kt`).
  **Demo mode (2026-12-02, branch `demo-mode`):** the same simulated link, wired into the app
  in debug builds with a scripted "Demo Contact" (`shared/.../demo/`), so screens,
  notifications and notification taps can be clicked through in a simulator or emulator. See
  the README. Covered by `DemoContactTest`, and on iOS by the XCUITest suite
  `iosApp/iosAppUITests` (**11 tests**: the five demo flows, the two-pane iPad layout and
  four keyboard cases, all passing on the iPhone 17 Pro and iPad Pro 11 simulators on
  2026-12-03). **Not re-run since the 2026-12-04 chat change** that replaced "Disconnect" with
  a back arrow while disconnected — three tests tap "Disconnect" — because there is no Xcode
  on this machine. Android has no UI tests yet.
  Found by the UI tests and fixed the same day: Server Mode listed every client as "Unknown
  Device" (the core took names only from the transport, and on iOS a central has none; it
  now uses the name from the client's `Profile`), and the server chats' "Disconnect" button
  only left the screen (now "Back").
  Still missing: `ServerViewModel` and `BroadcastChatViewModel` on their own, and anything
  that opens a real Room database. **Seeded database fixtures** are parked (see Deferred).
  What remains of the old migration-test item is a release gate, not a test: a genuine chain
  must be built before the first install outside the two test phones.

---

## Recommended order

1. ~~**A1 + A2 + A3 as a single piece of work.**~~ Done.
2. ~~**E1 (foreground service).**~~ Done.
3. ~~**B + C.**~~ Done (2026-11-17/18), except C4 (parked, see Deferred).
4. ~~**E4 (notification fixes).**~~ Done (2026-11-18; direct reply 2026-12-07).
5. **Next:** verify E4, B5 and C3 on two phones (none of them has run on a device yet), then
   F2 (iOS on a device).
6. **Proposed:** M1–M6 from `design-identity-conversations.md`, then F0. F1 can start once
   M3 is in.

---

## Deferred — consciously skipped, not forgotten

Tracked in claude-mem work state as `deferred-debts`, so it resurfaces at session start.

| Item | Why it is parked | What would un-park it |
|------|------------------|-----------------------|
| **Database durability: migrations, schemas, snapshots** | Not a concern while the only installs are the two test phones. | **F0 — release preparation.** See below; deliberately not touched before then. |
| **C4 pagination** | A whole-history `Flow<List<…>>` into a `LazyColumn` is fine at 30 messages. | Histories in the hundreds, or a visible scroll stutter. |
| **Seeded database fixtures** | Parked indefinitely (user, 2026-11-18), and **no longer true as written**: four Robolectric classes in `androidUnitTest` now open a real Room database and run the real SQL (`ConversationDaoTest`, `GroupMembersDaoTest` and the others). What is still parked is a *shared fixture* — each of those builds its own world. | No date. Revisit only if something a fixture would have caught actually bites — the `ConversationDao` summary join is the exposed surface. |
| **`DeliveryStatus.Delivered`** | Never set; the status jumps `Sent` → `Read`. | Needs a transport-level ack distinct from the read receipt. |
| **Read receipts from the server's Group Chat** | A message mirrored into `broadcast` does not record which client sent it, so there is no one to address a receipt to. | If group chat gets real use: store the sender's peer id on mirrored rows. |
| **Typing indicator on server screens** | Wired client-side only. | Cheap; fold into B/C when touching those screens. |
| **D3 message grouping, D2 tap-to-retry** | Separators and relative times shipped; these did not. | Polish pass after C. Tap-to-retry must de-duplicate on `messageUuid`: the 5 s write deadline can report a false `Failed` for a message the peer did receive. |
| **Auto-reconnect gives up after five attempts** | Manual **Connect** in the chat (2026-12-04) covers the gap, so an outage longer than ~2 min costs one tap rather than a dead screen. | A background rendezvous, or attempts that keep going at a long interval while the chat is open. |
| ~~**Naming a peer before you connect to it**~~ | **Done in M1 (2026-12-04):** a server advertises its display name (service data on Android, local name on iOS), so the picker shows it before anyone connects. Left over: the default display name is still the literal `"Bluechat"` until the user sets one. | Change the default when it bites: a first-run prompt, or the device model as a default. |
| ~~**Housekeeping found in the 2026-12-18 doc/code crosscheck**~~ **DONE 2026-12-27.** | None of it changed behaviour. | One cheap pass: `MAX_RECONNECT_ATTEMPTS` is declared twice (the banner's copy in `ChatScreen.kt`, the real one in `KableCentralController.kt`); `ServerViewModel` and `BroadcastChatViewModel` are the only ViewModels with no tests; three test-compile warnings (a renamed override parameter in `ConversationsViewModelTest`, quoted test names in `DemoContactTest`). **Done:** the limit now lives once, on `BleController`; `ServerViewModel` and `BroadcastChatViewModel` have 11 tests between them, each proven against a deliberately broken ViewModel; the quoted names are gone and `SimulatedDevice`'s `@ExperimentalStdlibApi` opt-in is explicit, which was due to become a compile error. The renamed-parameter warning no longer occurs. One warning is left on purpose: `advertisement.identifier.toString()` reads as redundant on Android, where kable's `Identifier` is a `String`, but it is a `Uuid` on Apple, so removing it breaks the iOS build -- there is now a comment saying so. |
| ~~**Rethink the Bluetooth on/off error behaviour as a whole**~~ (user, 2026-12-04) | **Code done 2026-12-07, not device-verified.** One source, `BluetoothRadio` (Android: `ACTION_STATE_CHANGED`; iOS: a state-only `CBCentralManager`). The chat list, picker, chat and server screens show its message first, derived, so it goes when the radio is back. The Android server follows it instead of its own receiver; both servers go to `ServerState.WaitingForBluetooth` instead of `Error`. The client's reconnect waits for the radio without spending its five attempts, and a failed scan retries the moment the radio is back. The session service stays up while a server waits for Bluetooth or a client reconnects. M3's silent failures now show: a peer failing the identity check, and a send that timed out in the handshake, each retired when its cause goes. Tests: `ConversationsViewModelTest`, `DeviceViewModelTest`, `KableCentralControllerTest`, `PeripheralServerCoreTest`. | On two phones: radio off/on with the server running, with a client connected (now beyond 2 min), and the picker open. |

---

## Decisions

### E2 — a peer is found by name, not by its address (decided 2026-12-26)

A BLE random address rotates whenever the peer's radio cycles, and an **established**
connection keeps the address it was made with, so three or four addresses for one peer can be
in play at once. Replaying a stored `lastTransportId` therefore reaches nobody, at a 30 s
timeout per attempt, while the peer sits there advertising healthily — and the server never
sees the attempt at all. Found on three devices, 2026-12-26; see
`doc/device-test-findings.md`.

So the reconnect and the in-chat Connect now resolve the address at the moment of dialling,
and the question they ask is "where is *this peer* now", not "is this address still good":

- An address is only worth dialling while the peer is **still advertising it**
  (`BleDevice.NEARBY_WINDOW_MILLIS`). A cached advertisement that has gone quiet is not an
  idle device, and dialling it is pure cost.
- When it has gone quiet, **M1's advertised name** picks the address to try instead
  (`PeerAddressResolver`). It is the only stable thing about a peer that is visible before a
  link exists: the peer id (M3) arrives in the profile, once a link is already up.
- The caller passes the identity it wants — `BleController.connect(deviceId, advertisedName)`.
  That matters most after a restart, when nothing has been seen at the stored address and
  there is no remembered name to match it by.

**The name is a hint, never a claim about who answered.** It is at most 12 bytes, the user
chooses it, and two people may share one. That is acceptable because it only picks which
address to *try*: the handshake still decides who is at the other end, and conversations are
keyed on the peer id, so a wrong guess shows up as being connected to the wrong person rather
than as their messages landing in someone else's chat. With no positive evidence, the address
the caller asked for is used unchanged — no sighting is not evidence of absence.

A consequence worth stating: a peer that advertises **no** name cannot be followed at all. M1
cannot put a name on the air below API 26 either (same findings document), which is another
reason to consider raising `minSdk`.

### E3 — symmetric peer: NO (decided 2026-11-17)

The app keeps the **asymmetric** model: one device is explicitly put into Server Mode and the
other scans and connects to it. Phase A did not change this — the protocol layer is
role-agnostic, but the roles themselves stay distinct.

Consequences to keep in mind for later phases:

- Two installs cannot talk until somebody volunteers as the server; that is accepted.
- Phase B/C must not assume a conversation can be opened from either side at will. The
  contact list and chat list need to show that a peer is only reachable when one end is
  advertising.
- **E3 is therefore struck from Phase E**, and E2 (auto-reconnect) means "the client
  reconnects to a known server", not a mutual rendezvous.

### E1 — the server keeps advertising while backgrounded (decided 2026-11-17)

Android requires a persistent notification for any process that holds the radio in the
background, so the question was whether to accept one. We did.

- A chat app that only receives while you are looking at it is not a chat app, so the server
  keeps advertising and connections stay open after the app leaves the screen.
- The cost is an ongoing "Bluechat is active" notification on the low-importance
  `bluechat_session` channel. It is silent, badge-free, carries a **Stop** action and a tap
  target into the app, and it names what is actually happening ("Discoverable, 1 connected").
- Stopping is now explicit -- the Stop Server button or the notification action -- rather than
  a side effect of navigating back.
- The service does **not** restart itself after a process kill (`START_NOT_STICKY`). The GATT
  server and any connection are gone by then, so restarting would only put up a notification
  for a session that no longer exists.

Note for E2: this is what auto-reconnect will hang off. Starting the service from a background
trigger rather than a tap will run into the API 31+ background-start restriction, which the
current launcher sidesteps because every session today begins with a user action.

### Merge with Phase 9 (2026-11-17)

`origin/dev` had grown a Phase 9 from the same `b59f670` base: offline queue, read receipts,
typing indicators, auto-reconnect, favourites, signal quality and 23 tests. Merged here.

**Wire protocol: one had to go.** Phase 9's `BleMessageProtocol` (a one-byte type tag plus
`"uuid|text"`) was removed in favour of `data/protocol/`. It has no framing and no MTU
negotiation, so keeping it would have reinstated the ~20-byte ceiling that Phase A existed to
remove. Its two features were ported onto the framed protocol as `Envelope.ReadReceipt` and
`Envelope.Typing`, so nothing Phase 9 could do was lost.

**Schema.** Both branches had written a different `MIGRATION_2_3`. The published chain won and
the peer directory moved to 5->6; the database is now version 6 with all four tables.

**Three regressions were kept out.** Phase 9 predates the blocker fixes, so its
`write()` calls still use kable's `WithoutResponse` default, its `ChatViewModel` still
collects inbound messages per-screen, and its `DeviceViewModel.onCleared()` still calls
`release()` on an application-scoped singleton. The merged code keeps the fixed forms.

### Schema changes: wipe, never migrate (decided 2026-11-17)

The five hand-written `Migration` objects (v1 through v6) were **deleted**, and
`createDatabase` now registers `fallbackToDestructiveMigration(dropAllTables = true)` plus the
same on downgrade. From here a schema change is a version bump and nothing else: Room drops
every table and recreates the database empty, and tests seed the preconditions they need.

Why, on the user's instruction: the project is pre-release and the only two installs are the
test phones, which are `pm clear`ed routinely. The chain protected nobody. It was also already
partly fiction — Room had never exported schemas `3.json` or `4.json`, so two of its six links
had never been validated — and it had already cost real work, since Phase A and Phase 9 each
independently claimed version 3 and the collision had to be untangled during the merge.

Every exported snapshot is **kept** (`1`, `2`, `5`, `6`), and export stays on. They were
briefly deleted as dead weight and then restored on the user's instruction, which is the right
call: a snapshot per version is what makes the chain testable once it is rebuilt. `3` and `4`
were never generated by Room at all and would have to be reconstructed.

The cost is recorded in **Deferred** above as a release gate, and it is a hard one: with no
chain, the first external install cannot ever be upgraded in place.

### F0 — database durability (release preparation only)

**Scope note (decided 2026-11-17):** none of this is current work. Migrations, per-version
schemas and populated snapshots are picked up **when release builds and intensive testing
start**, and not before. Until then a schema change stays a version bump plus a wipe, and
tests seed what they need. The point of writing it down now is so the shortcut is a recorded
decision with a known price, rather than something discovered late.

What F0 consists of

:

**1. The wipe is unconditional, and must not stay that way.** `createDatabase` registers
`fallbackToDestructiveMigration` for every build, so a **release** APK would erase a real
user's conversations exactly as silently as a debug one does on the test phones. The value
this needs, visible from `commonMain`, **exists since 2026-12-02**: `com.bluechat.util.isDebugBuild`
(the shared library's `BuildConfig.DEBUG` on Android, `Platform.isDebugBinary` on iOS), so no
convention plugin is needed. It is deliberately not applied to the database yet: before the
migration chain exists, a release build would crash on a schema bump instead. At F0:

| Variant | Behaviour |
|---------|-----------|
| debug | `fallbackToDestructiveMigration`, as now — wipe freely, reseed from fixtures. |
| release | `addMigrations(…)` only. A **missing migration fails the build** rather than quietly degrading into a wipe. |

That last clause is the point of the whole exercise: the failure mode we are avoiding is not
"no migration written", it is "no migration written and nobody noticed".

**2. Keep a populated database snapshot per schema version.** Two artefacts that are easy to
confuse:

- **Exported schema JSON** — Room already writes these to `shared/schemas/`. `1`, `2` and
  `5`–`10` are present. `3` and `4` were never generated, so they would have to be
  reconstructed.
- **A populated `.db` file per version**, committed as a fixture. This earns its keep twice
  over: migrating a real old database forward is the only honest test of a chain, and a
  ready-made database with messages, peers and contacts already in it spares every test from
  seeding its own preconditions — which is the testing approach this phase is relying on.

Snapshots must be produced by a reproducible fixture builder rather than pulled off a handset.
A database copied from a device reads **empty** unless its `-wal` file is checkpointed in
first; that already cost us an investigation during the E1 device testing.

### C1 — the conversation list is derived, not stored (decided 2026-11-18)

`conversations` holds **only** the three flags a user sets: pinned, muted, archived. The things
a chat list usually caches -- `lastMessageAt`, the message preview, the unread count -- are
computed by `ConversationDao.observeSummaries` on every read instead.

The reason is that storing them means writing two tables on every message and then owning the
bug where they disagree. A derived list cannot drift from the history it summarises, and there
is no "create the conversation" step to forget: a conversation exists because it has messages.
The flags row is created lazily, the first time a flag is set, which is why the query LEFT
JOINs it — an absent row means "all three false", not missing data.

If that query ever becomes the bottleneck, caching it is a measurable optimisation to make
then. At the current scale it is not one, and the roadmap's own C4 note about history size is
the signal to revisit.

### C2 — a conversation has to know which BLE role owns it (found on device, 2026-11-18)

Making the chat list the home screen exposed something the old navigation hid. The list routes
by conversation id, but the two BLE roles are deliberately asymmetric (see the E3 decision), and
a conversation with a peer that dialled *us* can only be replied to through the peripheral role.

Routing everything to the client chat screen looked right -- the history rendered perfectly --
and would have failed every reply, because the central-role connection does not exist on the
server. It showed up on device as a red "disconnected" dot on a screen that had just displayed
a live conversation.

So `Conversation` carries `peerTransportId`, and the list checks it against the server's
connected clients to choose the screen. Verified both directions on two phones: client to
server, then a reply from the server's own chat list back to the client.

This also forced **defect #14** to be fixed rather than deferred. The `broadcast` mirror ran for
both roles, which was a harmless duplicate row while a client had no group screen to show it --
but the chat list would have surfaced it as a phantom "Group Chat" conversation on a device with
no group. Inbound messages now carry their role, and only the server mirrors.

### C5 — there is no "clear history" separate from "delete chat" (2026-11-18)

The roadmap listed these as one item, and building it showed they are the same operation.

Because C1 made the chat list **derived from the messages**, a conversation with no messages
does not appear at all. Clearing a conversation's history therefore removes it from the list;
there is no empty-but-present conversation to leave behind. So the app offers one action,
Delete, rather than two that differ only in a distinction the data model cannot express.

What it removes, in a single transaction: the messages, anything still queued in the outbox for
that conversation, and the conversation's own flags row. The outbox matters -- deleting the
messages but not the queue would leave a conversation that has vanished from the UI while still
trying to transmit.

The **contact is kept**, mirroring B3's contact delete, which keeps the messages. Each action
removes only what the user pointed at, and the confirmation dialog says which is which.

That pairing also closes a dead end B3 created: deleting a contact leaves its conversation
behind, titled by a raw peer id. Until C5 there was no way to remove it.

One wording bug worth recording, caught on device: the dialog reassured the user that the
contact "stays in your contacts" unconditionally -- including for exactly the orphaned
conversation whose contact had already been deleted, which is the case where the title is a raw
id. It now checks `isKnownContact` and says the peer is not in contacts instead.

### UI — brand hues kept, contrast tested, Material icons, two panes from 700 dp (decided 2026-12-03)

- **Colours:** old rose, vanilla, slate grey and plum stay the brand, but every Material 3 role
  now has a value in light and dark, plus app colours for what Material has no role for
  (bubbles, status, star, warning). The tests check the contrast, not a style guide:
  `ThemeContrastTest` fails a pair under 4.5:1 (text) or 3:1 (graphics). It moved dark
  `primary` a shade lighter than old rose, which read at only 4.3:1 on dialogs.
- **Icons:** `material-icons-extended` instead of emoji. Emoji look different per platform,
  cannot be tinted for contrast, and needed hand-written labels anyway. The artifact is large,
  but R8 and the Kotlin/Native linker keep only the icons used.
- **Two panes** from 700 dp rather than Material's 840: iPad portrait (744–834 dp) gets the
  list beside the chat, as do tablets and phones in landscape. One NavHost serves both
  layouts, so a window resize never loses the open screen. The iPad app allows Split View;
  iPhone stays portrait-only.

### M1 — the advertised name is service data under our own UUID (decided 2026-12-04)

- **Why not manufacturer data:** it would leave more room (26 bytes instead of 12), but needs a
  company identifier. The only free one, `0xFFFF`, is reserved for testing and does not belong
  in a release. Service data keyed on our own 128-bit service UUID needs no assigned number.
- **The cost is length:** 12 bytes of UTF-8, which is 12 Latin letters and fewer with accents
  or emoji. That is enough to tell people apart in a picker. The full name arrives in the
  profile on connect.
- **iOS cannot send service data** as a peripheral, so an iOS server advertises the name as
  its local name, in the foreground only.
- **Not yet seen on a phone:**
  - that Android's scan record and CoreBluetooth both report 128-bit service data from a
    scan response;
  - that an Android stack accepts a scan response filled to exactly 31 bytes. If it does
    not, the server retries without the name, so advertising still works.

### M3 — `cryptography-kotlin`, and Kotlin 2.3 to get it (decided 2026-12-07, D6)

- **Why this library:** it is the only multiplatform one with Ed25519 on both platforms that
  also brings X25519, ChaCha20-Poly1305, HKDF and PBKDF2 for F1 and export (§6; on iOS PBKDF2 needs
  its second Apple provider, see M5). On Android it
  uses BouncyCastle, because the platform has Ed25519 only from API 33 (minSdk is 24); on iOS
  CryptoKit, which Kotlin/Native cannot call directly.
- **Why not the libsodium binding** (the design's front runner): its current release needs
  Kotlin 2.4. Ed25519 arrived in `cryptography-kotlin` only with 0.6.0.
- **The cost:** 0.6.0 is built with Kotlin 2.3.20, and a Kotlin/Native 2.2 compiler cannot read
  its klibs, so the project moved from Kotlin 2.2.21 to 2.3.21 (KSP 2.3.15). Everything else
  stayed: Compose Multiplatform 1.10.1, AGP 8.12.2, Gradle, Room. kable is a composite build
  and compiles with its own Kotlin 2.2.21, at the same commit. The Android build also gains
  BouncyCastle (`bcprov-jdk18on`), which R8 trims in release.
- **No `signed` capability:** a build that sends a `Hello` signs; a peer is verified exactly
  when its id is a key. See the design doc, §5.5.

### F1 — seal every link; M3 builds unsealed until F0 (2026-12-07; D8 proposed, not yet confirmed)

- **Per link, not per message.** Keys come from ephemeral X25519 keys made for each link and
  never stored (except, on iOS, for the life of a link carried over a relaunch). A stolen
  identity key later does not open recorded traffic. Messages stay in the clear in each
  phone's database, as before.
- **No new dependency:** `cryptography-kotlin` already had X25519, HKDF and ChaCha20-Poly1305
  on both providers (D6).
- **A verified M3 build gets in unsealed** and reads "Verified, not encrypted" (D8, proposed), like
  pre-M3 builds under D4, until F0. Between two F1 builds a link is sealed or refused.
- **Random nonces, counters as associated data.** Fresh keys per link keep random 96-bit
  nonces far inside their bound; the counter only orders and de-duplicates, in a window,
  because a client's sends are not serialised.

### M4 — a group message is signed by its author (decided 2026-12-27, D10)

Found when starting §4.4, by reading the code rather than the design. Design §4.4 said the host
*"forwards the unchanged envelope ... the host cannot rewrite it."* Both halves are false under
F1, and the relay as described does not work at all.

- **The host must open and re-seal.** `LinkGate` mints one ephemeral X25519 key per link, so
  A→host and host→B are different sessions. Members never talk to each other, so they never
  share one. A hosted group therefore means **the host reads every message**; that follows
  from the topology and no signature changes it.
- **Nothing bound a body to its author.** `Envelope.Text` has no signature; only `Profile` does.
- **And every member's gate would have dropped the relayed copy**, because `fromPeer` refuses an
  envelope whose `senderId` is not the link's peer.
- **Decided:** `Envelope.Text` gains an optional `authorSignature` for group messages, over a
  length-prefixed transcript (`"bluechat-group-message-v1"`, conversationId, senderId,
  messageId, sentAt, body). The gate admits a foreign `senderId` **only** with a signature that
  verifies against it. A peer id is an Ed25519 public key, so this needs no key lookup and no
  prior contact with the author; the guarantee is end-to-end instead of hop-by-hop, which is
  stronger than the link-peer rule, not weaker. Membership stays the coordinator's job, as for
  topics: the gate proves who wrote it, the coordinator decides who is in the conversation.
- **A new capability `groups`** keeps a group message away from a build that cannot verify it.
- **The host can still** read, drop, withhold, replay (bounded by the `(conversationId,
  senderId, messageUuid)` uniqueness) and, as owner, change the member list. It cannot forge,
  edit or backdate.
- **So a group never shows the direct chat's "Encrypted" badge.** The link is sealed; the
  conversation is not private from the host, and saying otherwise would be the app telling a
  lie. Groups get their own wording, naming the host.

### Defect #27 — an open server chat orphaned by a client's address rotation — DONE 2026-12-27

Found and reproduced during the 2026-12-27 device session, fixed the same day (`f1aa395`).

Fixed at the link layer rather than in the screen, which is the decision worth recording. The
server already learned each link's identity when the link came up (`LinkGate.peerId`) and then
discarded it, leaving every screen to work back from an address through the contacts table —
late by a database write, and wrong outright once the address had rotated. `ConnectedClient`
now carries `peerId`, and `BlePeripheralServer.sendTo` / `sendReadReceipt` take a peer id and
let the server resolve the link, so a send to an address the peer has already left cannot be
expressed. This retires the family #25 / #26 / #27 rather than its third instance.

Two consequences found while doing it, both covered by tests: a rotation briefly leaves two
entries for one peer, so an admitted profile drops any other link claiming it; and a peer
still mid-handshake cannot be named, so `awaitLinkFor` waits one out rather than losing the
"connected but silent" diagnostic.

Verified on the devices: the chat that read `Chat · Not connected` now reads
`SevenB · Connected · Encrypted` across a genuine rotation, and a message sent there is `Read`
and filed under the peer instead of `Failed` under a dead address. The group thread is
unaffected — it is keyed on `broadcast`, and `sendToAll` needs no identity.

### M4 — complete 2026-12-28, verified on three phones

All of §4.3–§4.6 is built and has run on hardware: topics and groups started from the app, a
group's name and a topic's name travelling (`conversation-update`, #43), the host's relay and
backlog, read counts tallied by the host, one chat screen for both BLE roles, and adding people
to a group that already exists.

**Adding people needed no new envelope**, which is the part worth remembering: a group's invite
already carries the whole membership and `insertMembers` ignores a conflict, so a member's copy
*grows* when a fresh invite names somebody new. The host guard lives in SQL beside
`nameTopicOwnedBy`'s. Everyone is told, not only the newcomer -- a group message is accepted
from a member and nobody else, so a member who never hears the new membership treats the
newcomer as somebody shouting from outside. Membership only grows; removing somebody is
leaving, which belongs to M6.

**Open and deliberate:** a member added to a group that already has an audience is given what
was said before they joined. That falls out of the spool and nobody has decided it is right.

### M5 — export and import — DONE 2026-12-27, verified on hardware (§6.3 included)

Both bundle kinds, as decided: **Identity** (key pair and display name) and **Full** (that plus
contacts, conversations, members and messages).

The file is `bluechat-export-<date>.bluechat`: the magic `BLUECHAT`, a length-prefixed
plaintext header, then the sealed body. The header is plaintext because a reader needs the salt
and the iteration count before it can derive a key, and wants to show what the file holds before
asking for a passphrase — but it is the body's associated data, so winding the iteration count
down breaks the file rather than weakening it.

Crypto is PBKDF2-HMAC-SHA512 at 210 000 iterations and ChaCha20-Poly1305, not the design's
Argon2id and XChaCha20-Poly1305: neither exists on both platforms, and CryptoKit has no Argon2id
at all. See decision M5-1 — the cost is real and is written down there.

**iOS: did not work until 2026-12-28.** Everything compiled, but the CryptoKit provider has no
PBKDF2, so every export and import failed. The iOS unit tests said so (21 failures) the first time
they were run on a Mac after M5. Fixed with `cryptography-provider-apple`, together with three
faults behind it: defects #45–#48 in `device-test-findings.md`.

`BackupBody` is mapped to and from the Room entities by hand so that a schema bump, which wipes
this project's database by design, never invalidates an export.

**What is done:** the format, both bundle kinds, export and import over the real stores,
refusal to import into an app that already has an identity or a history, and 19 tests.

**Since then, the same day:** the UI, the platform file I/O and "Remove this identity from this
phone" (§6.3), verified on Android phones. **Not run on an iPhone or iPad**, only on simulators.

### A newcomer's backlog is clamped at joining (decided 2026-12-28)

Nobody had chosen the old behaviour -- a member added to a group was handed its whole history,
because the host's spool is keyed on the group and knew nothing about when anyone joined. It had
never run on a phone either. Decided: **nothing from before they joined**, on the grounds that the
people who spoke could not have known this person would read it, and that an accident of how a
query was keyed is the weakest possible basis for a privacy default.

Schema 18 adds `conversation_members.joinedAt` and `GroupRelayDao.since` clamps against it. A
founding member is stamped `0` rather than the group's `createdAt`, so no clock skew can cost
them their own history. Considered and rejected: a window of the last N messages, which reads as
a reasonable compromise but has no principled N.

### D7 — reveal modes are per interaction (decided 2026-12-28)

Estimation is the first kind that must conceal answers, and the question was whether the host
holds them or commit-reveal does. **Both, chosen when the interaction starts** -- the mode is a
field of the `start` event, so every device enforces the same rules for that one interaction with
nothing to negotiate, and a participant can *see* which is in force rather than trusting it.

`host` is implemented first; `commit` is specified and deferred, because it is the larger half and
because an estimation where somebody commits and then leaves can never complete -- an answer that
should be shaped by a real use rather than guessed at. `commit` also needs its own capability, and
a build without it sees such an estimation **not at all**, which is the right failure.

Named for who can see early, not for the reveal: both reveal once at the end, so a name like
`REVEAL_ONCE` would describe only what they share.

Two things deliberately left out. **Throttling the host's fan-out is not on the wire**: state is a
pure function of the events, so batching changes when events arrive and never what a device
computes, and a BLE peripheral holds about seven links anyway, against the three ever run here.
And **new kinds need no protocol change** -- `kind` is a free string and `event` opaque JSON -- so
an **auction** (raised the same day) arrives as its own kind rather than as a reveal policy on the
vote machinery. It has a different state function: a high bid, an ordering, an end condition, and
public rather than hidden bids. Recorded in `doc/design-m6-votes.md` as a candidate.

### M6 step 1 — yes/no votes — DONE 2026-12-28, verified on three phones

Design: `doc/design-m6-votes.md`. Schema 15 → 16 for `interaction_events`; capability
`interaction.vote`; envelope `interaction`.

**A vote is events, not a message.** `VoteState` is a pure function of the events received so
far, so every device reaches the same tally and none of the rules needs a radio to test. Anyone
in a conversation may ask; only the asker's `close` counts; the last answer from a voter wins,
tied on message id so two phones agree; an unknown event type or choice is kept and ignored.
On the phones a voter changing their mind left **both** answers in the log with every device
picking the later one, which is the design working rather than a tidy special case.

Two things this cost, both recorded where they bite: `Envelope.Relayable` is now a **security
boundary** (`LinkGate` admits a foreign `senderId` for anything relayable that is properly
signed, so adding an envelope to that interface grants its senders the exemption), and the
author-signature context moved to `bluechat-group-message-v2`, so v1 and v2 builds cannot
verify each other's group messages -- F0 has to handle that properly.

**Open and deliberate:** hidden answers (D7) are deferred to estimation, where they are the
point; a vote has no closing time, because every device would have to agree on when it had
passed and the only clocks here are each author's own; and a member closing somebody else's
vote cannot be reached from the UI at all, so that rule is covered only in the simulation.
