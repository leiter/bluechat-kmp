# Bluechat-KMP — Architecture and Build History

**Last updated:** 2026-12-18 (`dev`; Part 1 was re-checked against the code on 2026-12-18,
after M1 and the connect-from-a-disconnected-chat change)

This document has two parts:

1. **Architecture reference.** How the app is put together *today*: modules, layers, routes,
   wire protocol, database and platform boundaries.
2. **Build history (Phases 1–8).** How the first version was built, kept for the reasoning
   behind early decisions. Where a later change replaced something, the history says so.

For **status, open work and dated decisions**, [`roadmap.md`](roadmap.md) is the source of
truth. Phase 9 and everything after it (phases A–F) is documented there. For defects found
on devices, see [`device-test-findings.md`](device-test-findings.md). For setup, see the
[`README`](../README.md).

---

# Part 1 — Architecture reference

## Overview

Bluechat-KMP is a peer-to-peer chat app over Bluetooth Low Energy, built with Kotlin
Multiplatform and a shared Compose Multiplatform UI for Android and iOS.

The two BLE roles are **asymmetric by design** (decision E3 in the roadmap). One device
goes into **Server Mode** (GATT peripheral, advertises and accepts several clients). Other
devices **scan and connect** to it (GATT central, built on kable). The protocol layer above
the transport doesn't depend on which role a device has.

Features as of today:

- **Conversation list** as the home screen. It is derived from the messages and has
  pinned/muted/archived flags.
- **Contacts** keyed on a stable per-install peer id, created automatically on first
  contact. The name a peer announces and the local nickname are kept separate, and contacts
  can be favourited or blocked.
- **Presence:** each contact shows as connected, nearby (advertising) or neither.
- **1:1 chat** in both roles, plus **group/broadcast chat** on the server.
- **Framed wire protocol** with MTU negotiation (up to 517), so message length isn't
  limited. Each profile announces the protocol version and capabilities the sender's build
  can receive (M1), stored per contact, so nothing is sent that a peer would drop.
- **A server advertises its display name** (M1), so the picker can name a device nobody has
  connected to yet.
- **Delivery and read receipts in both directions** (sent while the chat is on screen),
  **typing indicator, an outbox with retry, and auto-reconnect** with exponential backoff
  (five attempts), plus **Connect from a disconnected chat** for when those run out.
- **Notifications**, one per conversation, that open the chat when tapped, plus an Android
  **foreground service** that keeps the session alive in the background.
- **Settings:** display name (sent to peers in the profile envelope) and theme
  (System/Light/Dark).

## Project structure

```
bluechat-kmp/
├── settings.gradle.kts            # includeBuild("../kable") — kable dbb7599, see README
├── gradle/libs.versions.toml
├── composeApp/                    # app shell only
│   └── src/
│       ├── commonMain/.../App.kt              # NavHost, all routes
│       ├── androidMain/.../
│       │   ├── MainActivity.kt                # runtime permissions + setContent
│       │   ├── BluechatApp.kt                 # startKoin, starts coordinator + session launcher
│       │   └── service/
│       │       ├── BluechatService.kt         # foreground service (connectedDevice)
│       │       └── SessionServiceLauncher.kt  # starts/stops it from BleSessionMonitor
│       └── iosMain/.../  MainViewController.kt, KoinInit.kt
├── shared/
│   ├── schemas/                   # Room exports: 1, 2, 5–10 (3 and 4 were never exported)
│   └── src/
│       ├── commonMain/kotlin/com/bluechat/
│       │   ├── data/
│       │   │   ├── ble/           # KableCentralController, PeripheralServerCore, BleGattProfile,
│       │   │   │                  #   AdvertisedName (M1), InboundMessages, MtuNegotiation (expect),
│       │   │   │                  #   BleLog (expect), simulated/ (SimulatedBle)
│       │   │   ├── protocol/      # Frame, Reassembler, Envelope, ProtocolCodec, PeerMessageMapper
│       │   │   ├── db/            # ChatDatabase (v10), entities + DAOs for messages, outbox,
│       │   │   │                  #   contacts, conversations; ConversationSummaryRow,
│       │   │   │                  #   CapabilityColumn (M1), DatabaseFactory (expect)
│       │   │   └── repository/    # Chat, Contact, Conversation, MessageQueue, PeerDirectory impls
│       │   ├── domain/
│       │   │   ├── model/         # BleDevice, ChatMessage, Contact, Conversation, DeliveryStatus,
│       │   │   │                  #   ConnectionState, ServerState, ConnectedClient, PeerMessage,
│       │   │   │                  #   PendingMessage, PeerProtocol (M1)
│       │   │   ├── repository/    # interfaces: BleController, BlePeripheralServer, ChatRepository,
│       │   │   │                  #   ContactRepository, ConversationRepository,
│       │   │   │                  #   MessageQueueRepository, PeerDirectory, AppPreferences
│       │   │   ├── messaging/     # IncomingMessageCoordinator
│       │   │   ├── presence/      # PresenceTracker, Presence (B5)
│       │   │   ├── session/       # BleSessionMonitor
│       │   │   └── notification/  # MessageNotifier (interface), ConversationVisibility
│       │   ├── presentation/      # conversations, contacts, device, chat, server, settings,
│       │   │                      #   navigation/Routes, a11y/Descriptions,
│       │   │                      #   components (ChatBubble, Avatar, DateSeparator,
│       │   │                      #   TypingIndicator, StatusIndicators, Basics, list items)
│       │   ├── di/                # SharedModule
│       │   ├── ui/theme/          # Colors (OldRose, Vanilla), Theme
│       │   ├── ui/modifier/       # ClearFocusOnTap (iOS keyboard)
│       │   └── util/              # TimeFormatter (expect), BuildInfo (isDebugBuild), SignalStrength
│       ├── commonTest/            # 25 test files, 191 tests (protocol, central controller,
│       │                          #   server core, repository, coordinator, presence, visibility,
│       │                          #   theme contrast, routes, ViewModels, e2e)
│       ├── androidMain/           # AndroidBlePeripheralServer, MtuNegotiation, DatabaseFactory,
│       │                          #   AndroidAppPreferences, AndroidMessageNotifier, AndroidModule
│       └── iosMain/               # IosBlePeripheralServer, MtuNegotiation, DatabaseFactory,
│                                  #   IosAppPreferences, IosMessageNotifier, IosModule
├── iosApp/                        # Xcode project; build phase runs embedAndSignAppleFrameworkForXcode
└── doc/                           # this file, roadmap.md, device-test-findings.md
```

## Layers

```
┌───────────────────────────────────────────────────────────────────────┐
│ Presentation  (Compose MP + ViewModel → StateFlow<UiState>)           │
│  Conversations · Contacts · Device (new-chat picker) · Chat ·         │
│  Server · ServerChat · BroadcastChat · Settings                       │
└──────────────────────────────┬────────────────────────────────────────┘
                               │ reads Room-backed flows, calls repositories
┌──────────────────────────────▼────────────────────────────────────────┐
│ Domain                                                                │
│  interfaces: BleController, BlePeripheralServer, *Repository,         │
│              PeerDirectory, AppPreferences, MessageNotifier           │
│  process-wide: IncomingMessageCoordinator, BleSessionMonitor          │
└──────────────────────────────┬────────────────────────────────────────┘
                               │ implementations
┌──────────────────────────────▼────────────────────────────────────────┐
│ Data                                                                  │
│  commonMain: KableCentralController · protocol/ · Room ChatDatabase · │
│              repository impls · PeripheralServerCore (server logic) · │
│              inboundMessages (client frame decoding)                  │
│  androidMain: AndroidBlePeripheralServer (BluetoothGattServer)        │
│  iosMain:     IosBlePeripheralServer (CBPeripheralManager)            │
│  The two platform servers only make Bluetooth calls; all their logic  │
│  is in PeripheralServerCore, which the e2e tests run as well.         │
└───────────────────────────────────────────────────────────────────────┘
```

**Inbound messages flow in one direction only.** Both roles' `incomingMessages` flows are
collected by `IncomingMessageCoordinator`, which is started from `BluechatApp.onCreate()` /
`initKoin()` and runs for the life of the process. It decodes, drops messages from blocked
contacts, persists, mirrors server traffic into the `broadcast` thread, and raises
notifications. ViewModels only read from Room. This rule fixed defect #4.

**Notifications (E4)** are one per conversation. The coordinator skips muted conversations
and the one on screen (`ConversationVisibility`, set by the chat screens on resume/pause).
A tapped notification posts the conversation id to `ConversationDeepLinks`. `App` then
returns to the chat list and opens it through the list's own click handler.

**Long-lived singletons.** `BleController`, `BlePeripheralServer`, the coordinator and
`BleSessionMonitor` are Koin `single`s. ViewModels never `release()` them (defect #10).
`BleSessionMonitor` combines both roles' state into one flow. The Android
`SessionServiceLauncher` uses that flow to start or stop the foreground service.

**One shared scan, held by name (B5).** `BleController.setScanHold(holder, active)`: the scan
runs while any holder wants it and stops 2 s after the last one releases it. Holders are the
device picker (`startScan`/`stopScan`), auto-reconnect, and the chat list and contacts screens
while they are resumed (for presence). Results carry `lastSeenAt` and drop out after 30 s.

**Presence (B5).** `PresenceTracker` maps each contact, through the address it was last
reached at, to `Connected` (server client, or our connected central peer), `Nearby` (seen
advertising in the last 30 s) or `NotNearby`.

**"On screen" (E4, C3).** The chat screens report resume/pause to their ViewModel
(`onVisibilityChanged`). While visible, the conversation raises no notifications and its
existing one is cleared, and both roles send read receipts for what is showing.

## Navigation routes

Start destination: `conversations`.

```
conversations                     # home: chat list
├── devices                       # "New chat": scan + connect (central)
├── chat/{deviceId}?topic=…       # THE chat screen: either BLE role, direct, topic or group
│   └── conversations/{groupId}/add-members   # add people to a group we host (M4 §4.3)
├── conversations/new-topic       # start a topic (M4 §4.3)
├── conversations/new-group       # start a group (M4 §4.5)
├── contacts                      # contacts list
├── server                        # Server Mode control panel (peripheral)
│   └── server/broadcast          # the pre-M4 group thread, to whoever is connected
└── settings                      # display name, theme
    └── settings/backup           # export and import (M5)
```

**There is one 1:1 chat route, not two** (M4 §4.6). `server/chat/{clientId}` is **gone**:
`ChatViewModel` serves a peer we dialled and a peer that dialled us alike, and who the peer is
comes from `ChatPeer` while which role reaches it comes from the contact. Three screens with
three ideas of who the peer was is exactly what defects #19, #26 and #27 were -- one bug per
screen. Do not add a second chat screen or a second copy of the role rule.

A **client chat works while disconnected**: the top bar shows Disconnect only while there is
a link of ours to drop and a back arrow otherwise, and an `OfflineNotice` above the composer
names what is queued and offers **Connect**, which re-arms auto-reconnect, holds the scan
until the peer advertises (up to 12 s, then dials anyway) and dials the address recorded on
the contact (`lastTransportId`), never the conversation id.

`Routes.forConversation` decides what a row in the chat list opens: a direct chat or topic by
its person, a group we host by its own id, a group we are a member of by its host. The role
recorded on the contact is what resolves the address (defect #19) -- a conversation can only be
answered through the role that owns the connection. Route names live in
`presentation/navigation/Routes.kt`.

**Topics (M2)** open the same screen as the direct chat with their person, with `?topic=<id>`.
The screen then reads and writes that topic's messages and sends them with its id. The
connection, outbox and read receipts are still the peer's.

**A group opens that screen too, and the role decides how** (M4 §4.4/§4.6). As a **member** a
group is mechanically a topic whose person is the host, so it opens
`chat/<host address>?topic=<groupId>`. As its **host** there is no one person behind it, so the
route is `chat/<groupId>` and sending fans out through `MessageSender.sendToGroup`. A group we
host also offers **Add people** on the top bar; a member's copy does not, because only an owner
changes a conversation. Every conversation offers **Start a vote** (M6 step 1).

**Two panes from 700 dp** (`App.kt`): the chat list becomes a fixed pane on the left and the
NavHost fills the right; `conversations` then draws a "No chat open" placeholder. It is the
same NavHost and back stack in both layouts, so resizing (iPad Split View, a foldable) keeps
the open screen. Everything opened from the list replaces the right pane
(`popUpTo(conversations)`) instead of stacking; the open chat is highlighted in the list
(`Routes.selectedConversationId`). The iPad app no longer sets `UIRequiresFullScreen`.

## Platform boundaries

| Concern | Android | iOS |
|---|---|---|
| Koin init | `BluechatApp.onCreate()` with `androidContext()` | `KoinInit.initKoin()` |
| DB builder | `Room.databaseBuilder(context, name)` via `AndroidModule` | `Room.databaseBuilder(name)` via `IosModule`, file in `Library/Application Support` |
| Permissions | Runtime request in `MainActivity`. API 31+ `BLUETOOTH_SCAN/CONNECT/ADVERTISE`, ≤ 30 legacy `BLUETOOTH`/`BLUETOOTH_ADMIN` + location, `POST_NOTIFICATIONS` | `Info.plist` usage strings |
| Transport id | MAC address | CoreBluetooth UUID |
| Peripheral server | `BluetoothGattServer` + `BluetoothLeAdvertiser`; one frame at a time, each waiting for `onNotificationSent` | `CBPeripheralManager`; waits for "ready to update" when the transmit queue is full (not device-verified). Both delegate everything but Bluetooth calls to the common `PeripheralServerCore` |
| MTU | `requestMtu(517)` | Negotiated by CoreBluetooth |
| Background | `BluechatService` foreground service | `UIBackgroundModes` `bluetooth-central` + `bluetooth-peripheral`; state restoration for the server only (F2, 2026-12-07) |
| Bluetooth on/off (`BluetoothRadio`) | `AndroidBluetoothRadio`: `ACTION_STATE_CHANGED` | `IosBluetoothRadio`: a state-only `CBCentralManager` (also reports "not allowed") |
| Preferences | `SharedPreferences` (`bluechat_prefs`) | `NSUserDefaults` |
| Notifications | `AndroidMessageNotifier`: one `MessagingStyle` notification per conversation (tag = conversation id), tap opens the chat | `IosMessageNotifier`: grouped by `threadIdentifier`; asks for permission at start; shown in the foreground too; tap opens the chat (`UNUserNotificationCenterDelegate`) |

## Wire protocol

All traffic goes over one GATT characteristic. In both directions a payload is:

1. **An envelope**: a JSON-serialized `Envelope` (kotlinx.serialization, `ProtocolCodec`):

   | Type (`@SerialName`) | Fields | Purpose |
   |---|---|---|
   | `hello` | `senderId`, `nonce`, `ephemeralKey` | M3: first on every link. Claims an identity (the public key) and carries 16 random bytes (base64url) for the other side to sign. Builds before M3 drop it unread. `ephemeralKey` (F1): a fresh X25519 key for this link; M3 builds ignore it |
   | `sealed` | `senderId`, `seq`, `box` | F1: any envelope but `hello`/`profile`, ChaCha20-Poly1305-sealed for this link; `seq` is the associated data and is checked against a 64-wide replay window. Only to peers announcing `sealed` |
   | `text` | `senderId`, `messageId`, `sentAt`, `body` | chat message |
   | `profile` | `senderId`, `displayName`, `protocol`, `capabilities`, `signature` | identity exchange, sent by both sides on connect. `protocol` and `capabilities` (M1) say what the sender's build can receive; absent from builds before M1, read as version 1 with none. `signature` (M3): Ed25519 over the handshake transcript with the *receiver's* nonce; left out when answering a pre-M3 build |
   | `read` | `senderId`, `messageId`, `conversationId` | read receipt. In a group it names the group, and the host tallies it rather than relaying it |
   | `typing` | `senderId`, `isTyping` | typing indicator, never persisted |
   | `group-invite` | `senderId`, `conversationId`, `title`, `members` | M4 §4.5: tells a member it is in a group, carrying the **whole** membership. Sent on *every* connection, not once -- and a fresh invite naming somebody new is also how a member learns of an addition (§4.3) |
   | `sync` | `senderId`, `conversationId`, `since` | M4 §4.4: a member asks its host for what it missed. Answered only for a group this phone hosts, and only to a member of it |
   | `conversation-update` | `senderId`, `conversationId`, `title` | M4 §4.3 (#43): an owner names its own conversation. Matched on `ownerId` *and* `kind`, so it can neither rename somebody else's topic nor reach a group |
   | `group-read` | `senderId`, `conversationId`, `messageId`, `readers`, `of` | M4 §4.4: the host's tally back to an author -- who has read it, out of how many. The host counts rather than forwarding receipts, because only `text` is signed by its author |
   | `interaction` | `senderId`, `conversationId`, `messageId`, `sentAt`, `interactionId`, `kind`, `event`, `authorSignature` | M6 step 1: one event of a vote (`start`/`answer`/`close`). Relayed by a group's host exactly as `text` is |

   **`Relayable` (`text` and `interaction`)** is the one exemption in the protocol: these two
   carry an `authorSignature` over the author's own bytes, so a group's host may forward one
   and the receiving `LinkGate` admits a `senderId` that is *not* the link's peer. That makes
   the interface a security boundary -- adding an envelope to it grants its senders the
   exemption. The signature context is `bluechat-group-message-v2`; a v1 build and a v2 build
   cannot verify each other's group messages, which F0 has to handle properly.

   `senderId` is the stable per-install peer id: since M3 the install's Ed25519 public key,
   base64url (43 characters); a UUID for a build before M3. `PeerDirectory` maps transport
   addresses to it.

   **Handshake (M3):** each side sends `hello`, then answers the other's with a signed
   `profile`. `LinkGate`, one per link, admits nothing before that and afterwards only
   envelopes in the link's peer's name. A pre-M3 build sends an unsigned profile with a UUID
   id; it is let in as unverified until F0. Details: `design-identity-conversations.md` §5.5.

   **Sealing (F1):** with both Hellos' keys, the signatures cover them too and both sides
   derive two directional keys (X25519 → HKDF-SHA256). From then on everything is `sealed`,
   and plaintext is refused. Details: `design-f1-encryption.md`.

   **Compatibility rule (M1):** an older build drops an envelope type it does not know and
   ignores a field it does not know, both silently. So nothing newer than version 1 is sent to
   a peer unless its contact `supports()` the capability; otherwise send a readable fallback
   or offer nothing. Add a capability to `PeerProtocol.CAPABILITIES` in the same change that
   teaches this build to receive it. Announced: `sealed` (F1), `conversations` (M2), `groups`
   (M4) and `interaction.vote` (M6). A topic for a peer without `conversations` is refused
   rather than sent plain, in `ConversationDirectory.createTopic` and again in `MessageSender`,
   which resolves the topic's member and reads that contact (D9); a group leaves out a contact
   without `groups` at the picker. A vote falls back for a peer without `interaction.vote`, but
   only its **question**, sent as ordinary text -- an answer would arrive as noise mid-chat.

2. **Split into frames** (`Frame`, `Reassembler`) sized to the negotiated MTU (`MTU − 3`
   bytes per write). Each frame has a 10-byte big-endian header:
   `version(1) flags(1) messageId(4) sequence(2) total(2)`. Incomplete sets time out, and
   reassembly is capped at 256 KiB. UTF-8 is decoded only after reassembly.

Writes from the central always use `WriteType.WithResponse`, because the characteristic
declares only `PROPERTY_WRITE` (defect #2).

Notifications from the peripheral go one frame at a time, each waiting for
`onNotificationSent` before the next, and the frame size comes from the MTU *observed on
inbound writes* as well as from `onMtuChanged` — which the GATT server does not reliably
receive (defect #15).

### GATT profile (`BleGattProfile.kt`)

| Name | UUID | Use |
|---|---|---|
| `SERVICE_UUID` | `1706BBC0-88AB-4B8D-877E-2237916EE929` | the service. Advertised, and used as the scan filter |
| `CHARACTERISTIC_MESSAGE_UUID` | `275348FB-C14D-4FD5-B434-7C3F351DEA5F` | read / write / notify, carries all frames |
| `DESCRIPTOR_MESSAGE_UUID` | `45bda094-ff40-4cb8-835d-0da8742bb1eb` | custom descriptor on the message characteristic (inherited from BluetoothLEChat) |
| CCCD | `00002902-0000-1000-8000-00805f9b34fb` | standard notification descriptor. Required, see defect #3 |
| `CHARACTERISTIC_BLE_TRANSFER_UUID` | `482f1096-137b-46cc-8ca8-3457c15cc433` | reserved, not used |
| `DESCRIPTOR_BLE_TRANSFER_UUID` | `421ecb34-bb49-4b70-a5ea-042c1f38ec32` | reserved, not used |

**Advertising:** the advertisement carries only the 128-bit service UUID, which uses 18 of
the 31 bytes. The scan response carries the **display name** (M1, `AdvertisedName`):
- **Android server:** service data under `SERVICE_UUID`, 13 bytes (one format byte, then up
  to 12 bytes of UTF-8, cut at a character boundary). If the stack rejects it as too large,
  the server retries without it.
- **iOS server:** CoreBluetooth cannot advertise service data, so the name is the local name,
  advertised only in the foreground.

The scanner reads the service data first, then the advertised local name, then the OS's
cached name. A rename re-advertises at once. The phone's own Bluetooth name is not advertised,
and the app never renames the adapter (defect #7, B4).

## Database

Room KMP with the bundled SQLite driver, **schema version 18** (18 added
`conversation_members.joinedAt`, 17 `conversations.leftAt`, 16 M6's
`interaction_events`):

| Table | Holds |
|---|---|
| `chat_messages` | message history keyed on `conversationId`, with `senderId` (the author's peer id, `null` for our own), `messageUuid` (wire id), `deliveryStatus`, `readAt` |
| `pending_messages` | outbox keyed on `conversationId`, drained on reconnect |
| `contacts` | one row per peer id: `announcedName` (sent by the peer, untrusted), `nickname` (local, takes precedence), favourite, blocked, `lastTransportId`, `lastReachedAsServer` (which BLE role last reached the peer, defect #19) and the peer's announced `protocolVersion` + `capabilities` (M1, one text column, see `CapabilityColumn`). Looked up by **either** key: `contactId` or `lastTransportId`, because a chat's route argument is whichever was known when it was opened (defect #25) |
| `conversations` | pinned/muted/archived flags, plus (M2) `kind` (`Direct`, `Topic`, `Group`), `title` and `ownerId`. A direct chat's row is created when a flag is first set; a topic's when the topic is. Last message, preview and unread count are computed in `ConversationDao.observeSummaries` (decision C1) |
| `conversation_members` | a topic's *other* member (M2), or a group's members (M4). We are never listed. A fresh invite only ever **adds**; a member goes only by leaving, which comes from the host (M6). `joinedAt` is when the host added them, and clamps what their catch-up may contain -- `0` for a founding member, who has nothing withheld |
| `group_relay` | M4 §4.4: a host's spool of what a member may have missed, keeping each author's envelope **whole** -- a rebuilt copy would not verify, since the signature covers the author's own `sentAt`. Relay state, not history: an export does not carry it |
| `group_read` | M4 §4.4: who has read which group message, so the host can tally and tell the author |
| `interaction_events` | M6 step 1: one row per interaction event, unique on `(conversationId, messageId)`. Append-only -- a voter who changes their mind leaves **both** answers here and `VoteState` picks the later one |

**Conversation ids (M2, M4):** a direct chat's id is the peer's id, locally, and goes over the
air as *no* id. A topic's id is a UUID chosen by its creator and travels in
`Envelope.Text.conversationId`; since M4 a **group** has a real id of the same shape, with its
host in `ownerId` and its members in `conversation_members`. The pre-M4 `broadcast` thread
still exists beside them -- it has no membership and no host to resolve, which is why it keeps
its own screen.

`DeliveryStatus`: `Queued, Sending, Sent, Delivered, Read, Failed` (`Delivered` is not set
yet). `ConnectionState`: `Disconnected, Connecting, Connected, Disconnecting, Reconnecting`.
`ServerState`: `Idle, Advertising, Error`.

**Schema policy: no migrations.** A schema change is a version bump, and
`fallbackToDestructiveMigration(dropAllTables = true)` wipes the database. This is a
deliberate pre-release shortcut with a release gate (F0 in the roadmap). The v1 → v6
`Migration` objects mentioned in the history below were deleted.

## Tech stack

| Component | Library | Version | Notes |
|---|---|---|---|
| Kotlin | kotlin-multiplatform | 2.3.21 | since M3, for cryptography-kotlin; kable builds with its own 2.2.21 |
| AGP | android-application/library | 8.12.2 | |
| Gradle | wrapper | 9.2.1 | matches kable dbb7599 |
| Compose MP | org.jetbrains.compose | 1.10.1 | `compose.xxx` accessors (deprecated but needed) |
| BLE | kable-core | `dbb7599` = 0.42.0 + 2 (composite build) | `includeBuild("../kable")` |
| Serialization | kotlinx-serialization-json | 1.9.0 | wire envelope |
| DI | Koin | 4.1.0 | koin-compose-viewmodel |
| ViewModel | lifecycle-viewmodel-compose | 2.9.6 | JetBrains KMP |
| Navigation | navigation-compose | 2.9.2 | JetBrains KMP, string routes |
| Persistence | Room KMP | 2.7.1 | KSP 2.3.15 |
| Crypto | cryptography-kotlin | 0.6.0 | M3: Ed25519, SHA-256. BouncyCastle provider on Android, CryptoKit on iOS |
| SQLite | sqlite-bundled | 2.5.0 | |
| Coroutines | kotlinx-coroutines | 1.10.2 | |
| Tests | kotlin-test, coroutines-test, Turbine 1.2.0 | | `commonTest` |
| Android SDK | | compile 36 / target 35 / min 24 | compile 36 required by androidx.core 1.17.0 |
| Toolchain | | JDK 17 for kable | provided by the foojay resolver, see README |

## Kable integration

```kotlin
// settings.gradle.kts
includeBuild("../kable")          // Gradle substitutes com.juul.kable:* automatically

// shared/build.gradle.kts
implementation(libs.kable.core)   // no version, resolved from the composite build
```

`../kable` must be upstream [JuulLabs/kable](https://github.com/JuulLabs/kable) at
commit `dbb7599` (`0.42.0` plus two maintenance commits). 0.43+ needs Gradle 9.5+
and Kotlin 2.3+, and 0.44+ also needs AGP 9. The project uses
`AndroidPeripheral.requestMtu` and `maximumWriteValueLengthForType`, which are both present
there. One local commit on top, on branch `bluechat-pin`, adds the foojay toolchain resolver
to kable's `settings.gradle.kts` so Gradle can download JDK 17. The README has the snippet.

## Verification

Automated:

```bash
./gradlew :composeApp:assembleDebug
./gradlew :shared:testDebugUnitTest                 # 191 tests, incl. e2e over a simulated link
./gradlew :shared:compileKotlinIosSimulatorArm64
```

`commonTest/.../e2e/TwoPhoneConversationTest` runs complete app stacks against each other over
`data/ble/simulated/SimulatedBle.kt` (commonMain), so most of the list below is covered without phones. It cannot
cover the radio itself, the OS Bluetooth stacks, MTU negotiation or auto-reconnect.

On devices (two phones; there's no BLE in emulators). The procedure and the last results
are in `device-test-findings.md`:

1. Server Mode on phone A, **New chat** → scan → connect on phone B.
2. Client → server and server → client messages, including a long one (> 300 chars,
   multi-frame).
3. Group chat with all clients.
4. Read receipt: the server's message reaches `Read` once the client displays it.
5. Persistence across app restarts. Notification while on another screen or in the
   background.
6. Background the server: the foreground service stays `isForeground=true` and the peer can
   still connect.

## Known issues / notes

- Compose MP `compose.xxx` accessors are deprecated in 1.10.1 but still needed. Direct Maven
  coordinates such as `org.jetbrains.compose.material3:material3` don't exist.
- `kotlin.uuid.Uuid` and `kotlin.time.Clock` are experimental in Kotlin 2.2.21. A global
  opt-in is set in `shared/build.gradle.kts`.
- `kable-default-permissions` only adds manifest entries. Runtime permission requests happen
  in `MainActivity`.
- iOS has never been run on a device. See roadmap F2.
- Open defects and deferred work are tracked in the roadmap's **Deferred** table.

---

# Part 2 — Build history (Phases 1–8)

> These phases describe the first version of the app. Later work has replaced several
> details. Notes marked **Superseded** point to the replacement. Phase 9 and phases A–F are
> in `roadmap.md`.

## Original context

The project began as a KMP port of the BLE messaging in `BluetoothLEChat`, using kable as
the transport.

**Blueprint projects** (siblings on the original development machine, not in this repo):
- `BluetoothLEChat`: BLE features (GATT profile, central/peripheral roles, chat over BLE).
  `BLEChatProfile.java` is the source of the UUIDs, and `BLEPeripheralHelper.java` was ported
  for the GATT server.
- `BluetoothChat` / `BlueChat`: Compose UI patterns (DeviceScreen, ChatScreen, ChatBubble,
  ViewModel + StateFlow).

**Initial decisions** (still valid unless noted):
- kable as a **composite build** (`includeBuild("../kable")`).
- **Central role first**, peripheral later (Phase 7).
- **Material 3** with Compose Multiplatform.
- **Platform DB builders through Koin modules**, not expect/actual, because Android needs
  a `Context`.
- **Timestamps from `kotlin.time.Clock.System`**, without kotlinx-datetime.

### Phase 1: Project skeleton — DONE
- Gradle setup, `shared` + `composeApp` modules, minimal `App.kt` / `MainActivity` /
  `MainViewController`, Gradle wrapper 9.2.1.
- Deviations: the `compose-multiplatform` plugin was added back for the `compose.xxx`
  accessors; `compilerOptions { jvmTarget }` replaced `kotlinOptions`; compileSdk was raised
  to 36 for `androidx.core 1.17.0`; `activity-compose` was added for `setContent`.

### Phase 2: Domain models + Room — DONE
- Domain: BleDevice, ChatMessage, ConnectionState, BleController, ChatRepository.
- Room: ChatMessageEntity, ChatMessageDao, ChatDatabase, with `BundledSQLiteDriver`.
- `DatabaseFactory` is a plain function, and the platform builder comes from Koin.

### Phase 3: BLE central (kable) — DONE
- `BleGattProfile` UUIDs ported from BluetoothLEChat.
- `KableCentralController`: a scanner filtered on `SERVICE_UUID`, an advertisement cache by
  identifier, `characteristicOf(Uuid, Uuid)`, `observe` for incoming, `write` for outgoing.
- Global opt-in for `ExperimentalUuidApi` and `ExperimentalTime`.
- **Superseded:** raw-string payloads were replaced by the framed envelope protocol (Phase
  A). Writes now use `WithResponse` (defect #2). The incoming flow is a `flatMapLatest` over
  the current connection (defect #4).

### Phase 4: DI + wiring — DONE
- `SharedModule` plus `AndroidModule` / `IosModule`, `startKoin` in `BluechatApp` /
  `KoinInit`.
- Parametrised ViewModel injection for route arguments
  (`viewModel { params -> ChatViewModel(params.get(), …) }`).

### Phase 5: Compose UI (Material 3) — DONE
- DeviceScreen (scan list), ChatScreen (bubbles, input, disconnect), ChatBubble (asymmetric
  15 dp corners; OldRose `0xFFCD8B76` local, Vanilla `0xFFE1D89F` remote).
- `koinViewModel()` + `collectAsStateWithLifecycle()`; auto-scroll with
  `LaunchedEffect(messages.size)`.
- No Material Icons in KMP by default, so text buttons are used instead.
- **Superseded:** the home screen is now `conversations`, and `devices` is the "New chat"
  picker (C2). DeviceScreen got a `Scaffold`/`TopAppBar` (defect #6).

### Phase 6: Permissions — DONE
- Manifest: `BLUETOOTH_SCAN` (`neverForLocation`), `BLUETOOTH_CONNECT`,
  `BLUETOOTH_ADVERTISE`, `ACCESS_FINE_LOCATION`, `POST_NOTIFICATIONS`, and
  `uses-feature bluetooth_le`.
- Runtime request in `MainActivity` with an API 31+ split.
- iOS: `NSBluetoothAlwaysUsageDescription`, `NSBluetoothPeripheralUsageDescription`.
- **Later additions:** legacy `BLUETOOTH` / `BLUETOOTH_ADMIN` for API ≤ 30 (defect #1), and
  `FOREGROUND_SERVICE` + `FOREGROUND_SERVICE_CONNECTED_DEVICE` (E1).

### Phase 7: BLE peripheral/server — DONE
- `BlePeripheralServer` interface: `startAdvertising` / `stopAdvertising`, `sendToAll`,
  `sendTo`, and flows for `serverState`, `connectedClients`, `incomingMessages`.
  `sendTo` and `sendReadReceipt` take a **peer id**, not a transport address: the core resolves
  which link that peer is on at the moment of sending, and `ConnectedClient` carries the
  `peerId` its handshake proved (`null` until then) beside the `identifier` it is reached at.
  `sendToAll` needs no identity -- it fans out over every link.
- Android: `BluetoothGattServer` + `BluetoothLeAdvertiser`, clients tracked by MAC address.
- iOS: `CBPeripheralManager`, centrals tracked by UUID.
- Server UI: `ServerScreen` / `ServerViewModel`.
- **Later changes:** a standard CCCD was added (defect #3), `lastError` with readable
  advertise failure codes (defect #9), and leaving the screen no longer stops the server
  (defect #11).

### Phase 8: Quality-of-life — DONE
- Connection retry with exponential backoff, later extended by auto-reconnect (E2).
- Delivery status (`Sending/Sent/Failed`, later extended), broadcast chat
  (`BroadcastChatViewModel`, the `broadcast` conversation id), server 1:1 chat
  (`ServerChatViewModel`), notifications (`MessageNotifier`), Settings (display name, theme).
- **Superseded:** the display name was originally advertised by renaming the phone's
  Bluetooth adapter. That was removed in B4, and the name now travels in `Envelope.Profile`.
  The Room v1 → v2 migration for `deliveryStatus` was deleted under the no-migrations policy.
