# CLAUDE.md — Bluechat-KMP

BLE peer-to-peer chat app. Kotlin Multiplatform with Compose Multiplatform UI, for Android
(primary) and iOS. Read `README.md` for setup. For status and decisions, `doc/roadmap.md`
is the source of truth. `doc/plan.md` Part 1 is the architecture reference (routes, wire
protocol, GATT, schema). Its Part 2 is history.
`doc/design-identity-conversations.md` is the identity/conversations phase; M6's votes have
their own short design in `doc/design-m6-votes.md`. **M1–M5 are implemented** (protocol
versions, conversation ids, identity keys, topics and groups, export and import; see each
"As built" note), and M4 and M5 are hardware-verified on three phones. **M6 step 1 (yes/no
votes) and leaving a group are implemented and hardware-verified**; a newcomer's backlog is
clamped at joining (built 2026-12-28, **not yet on a phone**). The rest of M6 -- estimation,
games -- is still a proposal, and estimation's reveal mode is decided (D7) but unbuilt. F1
(sealing) is implemented and has run on phones throughout. F0 (durability and real migrations)
is the release gate and is deliberately *not* done, but its **tripwire is in**: a release build
refuses to open the database at all.

## Build and verify

```bash
./gradlew :composeApp:assembleDebug
./gradlew :shared:testDebugUnitTest                 # 577 tests (commonTest + androidUnitTest), after any logic change
./gradlew :shared:compileKotlinIosSimulatorArm64    # run this after touching commonMain or iosMain
./gradlew :shared:iosSimulatorArm64Test             # the same unit tests on iOS (CryptoKit, NSLog, ...)
./gradlew :shared:compileTestKotlinIosSimulatorArm64 # on Linux, run THIS after touching commonTest
```

- `../kable` must exist, **at upstream commit `dbb7599`** (`0.42.0` plus two commits). It is a
  composite build, not a Maven dependency. kable needs a JDK 17 toolchain: on this machine the
  system JDK is 17, so kable sits on plain `main` at that commit (checked 2026-11-19). On a
  machine without JDK 17, kable needs the extra local commit adding the foojay resolver — the
  README calls that branch `bluechat-pin`. Kable 0.43+ needs Gradle 9.5+ and Kotlin 2.3+
  (0.44+ also AGP 9), so it does not build here: since M3 this project is on Kotlin 2.3.21, but
  Gradle is still too old. kable compiles with its own Kotlin 2.2.21. Do not bump kable without bumping this
  project's toolchain too, and do not move kable off `dbb7599`.
- **Kotlin 2.3.21 / KSP 2.3.15** since M3: `cryptography-kotlin` 0.6.0 (Ed25519) is built
  with 2.3, and a Kotlin/Native 2.2 compiler cannot read its klibs. Do not go back to 2.2.
- If the build says "Cannot find a Java installation ... 17", there is no JDK 17 on the machine
  and kable lacks the foojay commit. Add it (see README) or install a JDK 17.
- A full clean build (Android + tests + iOS compile) takes about 11 minutes on this machine,
  so run it in the background.
- BLE behaviour can only be verified on two physical devices. Compiling and passing unit
  tests does not prove that a BLE change works, so say so instead of claiming it does.
- **Demo mode** (debug builds, Settings → Developer, or `-demo_mode YES` on the iOS
  simulator) swaps only the two Bluetooth bindings for the simulated link and a scripted
  contact (`shared/.../demo/`). Use it to click through UI and notification flows in a
  simulator. Like the e2e tests, it does not verify anything about the radio.
- **iOS UI tests** (`iosApp/iosAppUITests`, XCUITest, shared scheme `iosApp`) drive the app in
  demo mode, on an iPhone and an iPad simulator: `xcodebuild test -scheme iosApp -destination 'id=<simulator>'`. Compose exposes
  its semantics to them: a `TextField` shows up as a text view labelled by its placeholder,
  and an icon-only button needs a `contentDescription` to be findable (and readable by
  VoiceOver). The database persists between runs, so tests wait for their own unique text.

## Platform completeness

| Feature | Android | iOS |
|---|---|---|
| Central (scan/connect/chat) | kable — device-verified | kable — compiles, not device-verified |
| Peripheral / GATT server | `AndroidBlePeripheralServer` (`BluetoothGattServer` + `BluetoothLeAdvertiser`) — device-verified before the move to `PeripheralServerCore` | `IosBlePeripheralServer` (`CBPeripheralManager`) — not device-verified |
| MTU negotiation | `MtuNegotiation.android.kt` (`requestMtu(517)`) | `MtuNegotiation.ios.kt` (OS-negotiated) |
| Background session | `BluechatService` foreground service (`connectedDevice` type) | `UIBackgroundModes` `bluetooth-central` + `bluetooth-peripheral`; state restoration for the **server** only (`AppDelegate` → `onAppLaunch`, `LinkMemory`): a terminated app is relaunched for a client's write. A terminated central is not (see roadmap F2). Not device-verified |
| Notifications | `AndroidMessageNotifier`: one `MessagingStyle` notification per conversation, tap opens the chat, Reply action (`NotificationReplyReceiver`) | `IosMessageNotifier`: grouped per conversation, shown in the foreground too, tap opens the chat (`UNUserNotificationCenterDelegate`), Reply text action; `IosAppBadge`: icon badge = total unread |
| Preferences | `SharedPreferences` (`bluechat_prefs`) | `NSUserDefaults` |
| Database file | app database dir | `Library/Application Support/bluechat.db` |
| Peer id in transport | MAC address | CoreBluetooth UUID |
| Identity key (M3) | `AndroidIdentityKeyStore`: raw Ed25519 key, AES-GCM under a Keystore key | `IosIdentityKeyStore`: Keychain, after first unlock, this device only (survives an uninstall) |

## Architecture: what to know before changing things

- **Layers:** `presentation` (Compose + ViewModel exposing `StateFlow<UiState>`) → `domain`
  (interfaces + models) → `data` (implementations). Nearly everything lives in
  `shared/src/commonMain`. `composeApp` is only the app shell, plus the Android service.
- **Identity:** conversations and contacts are keyed on a **stable per-install peer id**
  that is exchanged in an `Envelope.Profile`, never on the transport address. The address
  maps to the peer id through `PeerDirectory`. Do not key new persistence on MAC/UUID.
  Since M3 the peer id **is the install's Ed25519 public key** (`LocalIdentity`, base64url,
  43 characters); `AppPreferences` no longer holds an id.
- **Every link runs a handshake, and `LinkGate` decides what passes** (M3, `data/identity/`).
  Each side sends a `Hello` with a nonce and answers the other's with a profile signed over it.
  One gate per link, in all three transports (server core per client, `KableCentralController`
  per `Link`, the simulated client). Before the handshake nothing passes; after it, only
  envelopes whose `senderId` is the link's peer. **Never trust an envelope's `senderId` on its
  own**, and never let a message reach the app around the gate. A key-shaped id gets in only
  with a valid signature; a pre-M3 build (UUID id) is let in unsigned as "Unverified" until F0
  (D4), so `Contact.isVerified` simply follows from the id. Sends wait for the handshake
  (`HANDSHAKE_TIMEOUT_MILLIS`, 5 s), *both* profiles: the other side's gate drops anything
  earlier, and the peer's keys are trusted only once its profile verified.
- **Every link between two F1 builds is sealed** (`doc/design-f1-encryption.md`). The Hellos
  carry ephemeral X25519 keys, the profiles sign them, and after that the gate `seal()`s every
  outgoing envelope and opens `sealed` ones on the way in, refusing plaintext. **Every
  transport writes through `gate.seal(...)`**; a new send path that skips it sends plaintext
  the other side will refuse. An M3 build (no `sealed` capability) stays unsealed (D8,
  proposed).
- **Outbound messages go through `MessageSender`** (a single): the chat screens and a reply
  from a notification (`NotificationReplies`). It stores first, under the id that goes on the
  wire, then sends or queues and records the outcome. Do not send from a ViewModel directly.
- **Inbound messages:** `IncomingMessageCoordinator` is the **only** subscriber to both
  inbound flows (central and server). It persists every message once and raises
  notifications. ViewModels read from Room and must **never** collect `incomingMessages`
  themselves, because that drops messages when no screen is open (defect #4).
- **Client inbound frames are decoded once.** `KableCentralController.incomingMessages` goes
  through `inboundMessages()` (`data/ble/InboundMessages.kt`), which decodes in one collector
  and shares the result. Do not turn it back into a per-collector `map { codec.decode(...) }`:
  the coordinator and an open chat share one reassembler, and multi-frame messages got lost.
- **The client's connection is a `Link` (`KableCentralController`).** Everything belonging
  to one connection checks it is still the current link before acting, `disconnect()`
  detaches before it suspends, `connect()` closes any previous link first, and every write
  has a deadline. Breaking any of these brought back the zombie link of defect #16. Never
  disconnect from a `viewModelScope`; use `disconnectIntentionally()`, which runs in the
  controller's scope. Tests: `KableCentralControllerTest`, with fake kable peripherals.
- **Singletons:** `BleController`, `BlePeripheralServer`, the coordinator and
  `BleSessionMonitor` are Koin `single`s that live as long as the process. ViewModels must not
  call `release()` on them in `onCleared()` (defect #10).
- **Scanning is shared:** new code holds the scan with `BleController.setScanHold(holder, true)`
  and releases only its own hold. Never call `startScan()`/`stopScan()` from anything but the
  device picker, or you stop someone else's scan (B5).
- **"On screen" is resume/pause, not ViewModel lifetime.** Anything that should only happen
  while a screen is visible (suppressing notifications, read receipts, presence scanning)
  hangs off `onVisibilityChanged`, which `App.kt` calls from `LifecycleResumeEffect`. A
  ViewModel stays alive with the app in the background.
- **Never send a peer what its build cannot receive.** Older builds silently drop unknown
  envelope types and ignore unknown fields. Each profile announces `protocol` and
  `capabilities` (M1), stored on the contact. Check `Contact.supports(...)` before sending
  anything newer than version 1, and fall back otherwise. Add a capability to
  `PeerProtocol.CAPABILITIES` in the same change that teaches this build to receive it.
  Announced so far: `sealed` (F1), `conversations` (M2), `groups` (M4) and
  `interaction.vote` (M6). A topic is refused for a peer
  without `conversations` in two places (D9) — `ConversationDirectory.createTopic` returns
  `null`, and `MessageSender` drops a topic send for a peer that has since *downgraded*,
  because `recordProtocol` replaces a contact's capabilities rather than merging them.
- **Wire protocol** (`data/protocol/`): payload = JSON `Envelope` -- `hello`, `profile`,
  `text`, `read`, `typing`, `group-invite`, `sync`, `conversation-update`, `group-read`,
  `interaction` (M6), and F1's `sealed` around everything but the first two -- split into
  frames with a 10-byte header (`Frame.kt` documents the layout),
  reassembled by `Reassembler`. Decode UTF-8 only after reassembly. Writes use
  `WriteType.WithResponse`, because the characteristic has no write-without-response.
- **The server addresses a client by identity.** `BlePeripheralServer.sendTo` and
  `sendReadReceipt` take a **peer id**, and the core resolves which link that is at the moment
  of sending (`linkFor`). `ConnectedClient` carries `peerId` alongside `identifier`, `null`
  until the handshake proves one. The server is the only part of the app that learns a link's
  identity when the link comes up, so it is the only one that can publish it without lagging;
  a screen working back from an address through the contacts table is both late and wrong once
  the address has rotated (defects #26, #27). An admitted profile also drops any *other* link
  claiming that peer, because a rotation leaves the old entry behind until the platform reports
  it gone -- late on iOS -- and a send could otherwise go to the corpse. Do not add a server
  send that takes an address.
- **A group's host holds what a member missed** (M4 §4.4 step 3, D3). `group_relay` keeps the
  author's envelope **whole**, not the fields to rebuild one from: the signature covers
  `sentAt`, the author's clock, and `chat_messages.timestamp` is when *we* received it, so a
  rebuilt copy would not verify -- and a field added to `Envelope.Text` later would quietly
  vanish. A member asks with `Envelope.Sync(conversationId, since)` and `GroupRelayStore`
  decides what it may have: only a group, only one **this phone hosts**, only for a member of
  it. The asker is the gate's `peerId`, never what the envelope claimed. These rows are relay
  state, not history: an export does not carry them, and §6.3 deletes them.
  A member asks when a host's link comes up (`IncomingMessageCoordinator`, as the central only
  -- a host is always the phone in Server Mode) and asks from `conversations.syncedUpTo`, a
  watermark that only moves **forward**, so a message that arrives late cannot make the host
  repeat everything after it. A watermark and not `MAX(sentAt)` for the same reason the spool
  keeps whole envelopes: `chat_messages.timestamp` is our arrival time. **Whether a group
  message may be filed is the coordinator's decision, not the gate's** -- the gate proved who
  *wrote* it, which for a relayed message is not the peer it came from, so membership is checked
  in `conversationFor`. Note the forward-only rule is written twice, in the DAO's SQL and in the
  in-memory fake. Both are now covered: `ConversationDaoTest` runs the real SQL.
  **Every transport signs where it builds the envelope** -- not in `LinkGate.seal`, which runs
  again on each hop. A relay unit test that builds its own signed envelope proves nothing about
  whether the app signs: `GroupRelayE2eTest` (three phones) is what catches that, and is the
  smallest thing that can, since the point of a relay is reaching a member never sent to.
- **An export file is not the database** (M5, `data/backup/`). `BackupBody` is mapped to and
  from the Room entities by hand, on purpose: the database is wiped and recreated on every
  schema bump, and these files exist to survive exactly that. Do not serialise entities into a
  backup, and move `BackupBody.version` only when that shape changes, never when the schema
  does. **An install counts as empty by its history, not by its key**: the app mints an identity
  during startup, so requiring none made import unreachable on every real phone. A key on an
  install with no contacts and no messages has never been announced to anyone. The crypto is PBKDF2-HMAC-SHA512 and ChaCha20-Poly1305, not the design's original
  Argon2id/XChaCha20, which CryptoKit cannot provide (decision M5-1). **CryptoKit has no PBKDF2
  either**: iOS needs `cryptography-provider-apple` beside the CryptoKit provider, and without it
  everything compiles and every export fails (defect #45). A new algorithm has to be *run* on
  iOS, with known answers (`BackupCryptoTest`), before it counts as available there.
- **The identity is read once, at startup, so changing it needs a restart.** `KeyPairIdentity`
  holds the private key in a field and Koin hands out one instance for the life of the process.
  An import or a "Remove this identity from this phone" (§6.3) therefore changes nothing that is
  already running: the handshake would keep announcing the old peer id while the database
  described the new one. Both go through `RunningIdentity`: `goQuiet()` stops the server and drops
  the link before the stores are touched, and `markReplaced()` makes `App` show only
  `StartOverScreen`, both panes included. Android's button relaunches through `AppRestarter`;
  iOS has no supported way to do that, so it asks the person. Anything else that replaces the
  stored key must do the same.
- **An export counts only once the platform says the file was handed over**, because "Remove this
  identity from this phone" is offered on the strength of it. On iOS that is the share sheet's
  `completionWithItemsHandler`, never the sheet having opened (defect #46).
- **Server logic is shared.** `PeripheralServerCore` (`data/ble/`) owns the client list,
  decoding, profile announcements and sending for both servers and the simulated one. The
  platform servers only translate Bluetooth callbacks into core calls and send one frame
  (`PeripheralServerCore.Transport`). Put new server behaviour in the core, with a test in
  `PeripheralServerCoreTest`, not in one platform class.
- **GATT:** one service, one message characteristic (`BleGattProfile`). Notifications
  require the standard CCCD `0x2902`. The custom descriptor alone is not enough (defect #3).
- **Conversations** are derived from messages, keyed on `conversationId`. A direct chat's id
  is the peer id, and on the wire it is *no* id. A topic (M2) has a UUID that travels in
  `Envelope.Text.conversationId`, a row in `conversations` (`kind`, `title`, `ownerId`) and its
  other member in `conversation_members` (`ConversationDirectory`). The coordinator files an
  incoming message by that id and accepts a topic message only from a member. Which BLE role
  can reach a peer is recorded on the *contact*, as `lastReachedAsServer`, alongside
  `lastTransportId` -- never on the conversation. A topic reaches its person the same way.
- **A client chat has to work while disconnected.** `ChatTopBar` shows Disconnect only when
  `canDisconnect` (a link of ours to drop) and a back arrow otherwise — on iOS that arrow is
  the only way back — and `OfflineNotice` above the composer offers Connect.
  `ChatViewModel.connect()` re-arms auto-reconnect, takes its own scan hold, and waits up to
  12 s for a *fresh* advertisement from the peer. It then dials by identity, not by the
  remembered address: it passes the contact's name alongside `lastTransportId`, and the
  controller resolves which address that peer is actually advertising now (see "Never dial a
  remembered BLE address"). Anything new that dials from a chat screen goes through the same
  resolution.
- **One chat screen, either BLE role** (M4, design §4.6). `chat/{conversationId}` is the only
  one-to-one chat route: `ChatViewModel` serves a peer we dialled and a peer that dialled us,
  and `server/chat/{clientId}` is gone. Who the peer is comes from `ChatPeer` (the server's
  client list first, then the contacts table, and the answer sticks); which role reaches it
  comes from `Contact.reachedAsServer`, with the live client list only as a positive signal.
  Sending goes through `MessageSender.sendToPeer`, the single place that choice is made --
  `reply` delegates to it. **Do not add a second chat screen or a second copy of the role
  rule**: three screens with three ideas of who the peer was is what defects #19, #26 and #27
  were, one bug per screen. `ChatUiState.canDisconnect` says whether the link is ours to drop,
  because only the ViewModel knows.
- **A group opens the chat screen, and which role you have decides how** (M4 §4.4/§4.6).
  As a **member** a group is mechanically a topic whose person is the host, so
  `Routes.forConversation` sends it to `chat/<host address>?topic=<groupId>`: same screen, link,
  outbox and receipts as any topic. As its **host** there is no one person behind it, so the
  route is `chat/<groupId>` and `ChatViewModel.sendMessage` fans out through
  `MessageSender.sendToGroup` → `BlePeripheralServer.sendToGroup`, which builds and signs the
  envelope **once**, spools it, then sends it on each member's link. Building it once is what
  makes the spooled copy the same message, `sentAt` included, which the signature covers. A
  host's own group message counts as **sent once it is held**: a member that is away is what the
  backlog is for, not a failure. Only the pre-M4 `broadcast` thread still has its own screen --
  it has no membership and no host to resolve.
- **A topic is started from the chat list, and its name is required** (M4 §4.3,
  `presentation/topic/`). `createTopic` had no caller in the UI at all until then: the
  machinery was built and tested and no person could reach it. A group's name is optional
  because a group is obviously a group; an unnamed *topic* is a second row with the same
  person's name on it and nothing to tell the two apart, so `canCreate` requires one. Only
  contacts announcing `conversations` are offered (D9) -- `createTopic` refuses the rest
  anyway, and leaving them out is what stops the offer being made. Its name travels in
  `Envelope.ConversationUpdate` (#43): on creation, for somebody already connected, and on
  every connection after, the same two moments a group's invite uses and for the same reason.
  **Only an owner names its own conversation** -- the owner is the link's peer, never a name
  off the envelope, and `nameTopicOwnedBy` matches on `ownerId` *and* `kind = 'Topic'`, so a
  peer can neither rename a topic of ours nor reach a group through that door. An update for a
  topic we have not heard of creates it, so a name can arrive before the first message. Both
  transports implement it, unlike a group's invite: a group's host is always the phone in
  Server Mode, but a topic belongs to whoever made it, which may be the phone that dialled.
- **Adding people to a group** (M4 §4.3) needed no new envelope: a group's invite already
  carries its whole membership, and `insertMembers` ignores a conflict, so a member's copy of a
  group *grows* when a fresh invite names somebody new. `addMembersToGroupWeHost` keeps the
  host guard in SQL, beside `nameTopicOwnedBy`'s, and refuses a topic as well as a group of
  somebody else's. **Everyone is told, not only the newcomer**: a group message is accepted
  from a member and nobody else, so a member who never hears the new membership refuses the
  newcomer's relayed messages -- he is shouting from outside. Membership only grows; removing
  somebody is leaving, which is M6. The action sits on the chat top bar and only for a group we
  host (`ChatUiState.hostedGroupId`), because only an owner changes a conversation.
- **Leaving a group: membership changes come from the host, always** (M6). A leaver tells its
  host, the host tells the rest (`Envelope.GroupLeave`, capability `groups.leave`), exactly as a
  group's read counts are tallied rather than relayed. No new concession: a host wanting somebody
  gone could already stop relaying them, and it is the only arrangement where members agree who
  is in the group. It cannot ride on `GroupInvite` -- `rememberGroup` only ever *widens*, so an
  invite cannot express a departure however it is phrased. `GroupDeparture.verdict` holds the
  rules: as a host, a member may only leave *itself* (else one member evicts another); as a
  member, only our host may say so. **A host may not leave its own group** -- it is the relay,
  the spool and the tally, and on a member's copy the host is listed in `members`, so announcing
  its departure makes every member drop the peer the group is reached through and then refuse the
  host's own messages as an outsider's. The group would break, not end. The leaver keeps its
  history and loses the composer (`leftAt`); deleting the conversation is a separate act.
- **A member added later is given nothing from before they joined** (M6, 2026-12-28). The people
  who spoke could not have known they would be reading it -- the group did not include them. The
  clamp is in `GroupRelayDao.since`'s SQL, against `conversation_members.joinedAt`, so there is
  one place to get it wrong; `COALESCE(..., 0)` means a missing join time behaves as before
  rather than silently emptying somebody's catch-up. A founding member is stamped `0`
  deliberately, not the group's `createdAt`: comparing our clock against an author's `sentAt`
  would withhold a message from a founding member whose clock runs behind ours, and zero cannot.
  The cut is therefore approximate across badly-set clocks, in the safe direction -- a message
  whose author's clock runs fast is withheld, not leaked. **The e2e tests cannot see this**: they
  run on in-memory DAOs, so they would only prove the fake clamps. What covers the caller is one
  Robolectric test through the real `ConversationDirectoryImpl` -- every DAO test would still
  pass if it handed `joinedAt = 0`, and 0 means "was here from the start".
- **Blocking must work for somebody who is not a contact** (M6). `setBlocked` was
  `UPDATE contacts ... WHERE contactId`, which matches no rows for a stranger, so it did nothing
  and said nothing -- and in a group the people to block are the ones you have never dialled.
  `ContactDao.block` creates the row. Note intake calls `peerDirectory.remember` *before* the
  block check, and for a relayed message that records the **author**, so the window is only
  before a member has ever spoken; `InMemoryContactDao.block` repeats the rule, because the e2e
  tests run through it and a fake that only updated would have let this pass.
- **An interaction fixes its own information policy when it starts** (D7, 2026-12-28). The
  `start` event carries `reveal`: `host` (the host holds answers until the reveal) or `commit`
  (commit-reveal, nobody sees early). Named for who can see early, since both reveal once at the
  end. `host` is what estimation will use first; `commit` is deferred and needs its own
  capability. **Throttling the host's fan-out is not on the wire** -- state is a pure function of
  the events, so batching changes only when they arrive. A **new kind of interaction needs no
  protocol change at all**: `kind` is a free string and `event` opaque JSON, so an auction or a
  game is a new rules object and a capability, not a wire change.
- **A vote is events, not a message** (M6 step 1, `doc/design-m6-votes.md`). `Envelope.Interaction`
  carries one event; `VoteState` is a pure function of the events received so far, so every
  device reaches the same tally and none of the rules needs a radio to test. Anyone in a
  conversation may ask; only the asker's `close` counts; the last answer from a voter wins, tied
  on message id so two phones agree; an unknown event type or choice is kept and ignored.
- **`Envelope.Relayable` is a security boundary.** `Text` and `Interaction` share it so the
  host's relay and spool are written once -- and `LinkGate` admits a *foreign* `senderId` for
  anything relayable that carries a verifying author signature, which is the one such exemption
  in the protocol. Adding an envelope to that interface grants its senders the exemption, so do
  it deliberately. The e2e test is what catches the other half: the gate refused relayed events
  until this was widened, and no unit test could see it, because they build envelopes that never
  pass a gate.
- **An interaction event has no outbox.** A message queues; an event is small and idempotent,
  and the host's spool already re-delivers it, so it is filed locally and sent best-effort.
  `InteractionDraft` carries `sentAt` so our own copy and the one on the wire are the *same*
  event -- the signature covers that field, and a transport stamping its own clock would put
  our answer at a different moment from everyone else's view of it.
- **A group reaches nobody until its host says so** (M4 §4.5). Making a group writes a row on
  the **host only**, so `Envelope.GroupInvite` tells each member it is in one -- on **every**
  connection, not once at creation, since a group is made from contacts who are mostly not
  nearby. Without it a member files a message naming an unknown conversation as a *topic* with
  whoever sent it (`conversationFor`), so the host's messages land in the wrong kind of
  conversation and every other member's relayed message is dropped as coming from a non-member.
  An invite is trusted only as far as the link: the gate proved who sent it, and it can name no
  other host; `rememberGroup` keeps the host of a group it already knows, so a second peer
  cannot take one over, and only ever widens the membership. The host counts as a member on the
  receiving side -- its own messages must be accepted like anybody else's.
  The invite also **catches up on the spot, but only for a group it has just learned**. The two
  halves hang off different profiles (we ask when the host's arrives, the host invites when
  ours does), so on the connection where a group is first learned the asking has already
  happened and skipped it. Asking again for a group already known would put both requests in
  flight before either answer is filed, which no watermark can stop, and every message arrives
  twice -- as it did.
- **A bubble's spoken label must say what its visible one says.** A group message shows the
  read count in place of the tick, and `describeMessage` went on saying "Sent" -- so a
  screen-reader user heard the wrong thing while the screen read "Read by 1 of 2". Anything
  that changes what a bubble shows changes `Descriptions.describeMessage` too.
- **DAO tests run the real SQL, under Robolectric, in `androidUnitTest`.**
  `ConversationDaoTest` is the only place a query is executed rather than imitated by an
  in-memory fake, and `observeSummaries` is why it exists: it unions two sources, left-joins
  three tables and aggregates, so a mistake shows as a wrong *number* on a row that is still
  there -- a doubled unread count, not a missing conversation. Room's Android builder needs a
  Context, hence Robolectric and this source set; the queries live in commonMain and are the
  same ones iOS runs. Add a case here when changing that SQL, and **check it fails** with the
  change reverted: a query test written after the query passes whatever the query does. Note a
  scalar subquery returns its first row with or without `LIMIT 1`; what multiplies rows is
  joining `conversation_members` in the FROM clause, which doubles every aggregate.
- **An inbound message a conversation already has is dropped, not stored again.**
  `ChatMessageDao.insertIfNew` is what intake writes through, and the coordinator returns
  without notifying when it reports the message was already there. A message can arrive twice
  honestly: a host's catch-up handing back what is already filed, or D2's tap-to-retry, since
  the write deadline can mark a message Failed that in fact arrived. Per **conversation**, not
  globally -- a direct message is deliberately mirrored into the `broadcast` thread under the
  same id (defect #14), and that row is not a duplicate. A blank id never matches, or builds
  that send none would collapse into one message. One `@Transaction`, so two frames arriving at
  once cannot both pass the check. The sender's id is the only thing that can settle this:
  `timestamp` is our arrival time and differs on every delivery.
- **Anything that branches on what a conversation *is* must read `kind`/`hostId`, and be
  tested through a fake that has them.** `MessageSender.reply` sent every group through
  `broadcast` (to whoever is connected, naming no conversation) until M4 step 4; it now mirrors
  `Routes.forConversation`. No test could catch it, because `InMemoryConversationFlags` marked
  `isGroup` only for the literal id `broadcast`. `doc/device-test-findings.md` has a table under
  **"Open, and deliberately not fixed"** -- it is kept current, and it is not at the end of the
  file, since device sessions are appended after it. Read it before assuming a gap is news.
- **A group's read receipts go to the host, which counts** (M4 §4.4 step 4). A member's
  `ReadReceipt` carries the group, and the host records it in `group_read`, counts, and sends
  the author an `Envelope.GroupRead` with readers and a denominator. It does **not** relay the
  receipts: only `Envelope.Text` is signed by its author, so a forwarded receipt would name
  whoever forwarded it. The host is trusted to count honestly -- less than it is trusted with
  already, since it can drop the message instead. `GroupReadTally` asks the same four questions
  as the backlog (known, a group, hosted here, the reader is a member), the reader being the
  link's own identity and never a name off the envelope; the author comes from the spool, so a
  message the host never held cannot be acknowledged. A count for the host's *own* message is
  written straight in rather than sent. An author that is away is not told at the
  time and is brought up to date when its link next comes up (`resendGroupReadCounts`, beside
  the invites, which is the moment the host already has): the host is the one that knows, so it
  repeats itself rather than the author asking, which needs no new envelope. `countsOwedTo`
  asks the same four questions again, because the spool is searched by author and knows nothing
  about who may hear the answer. Capped at 50 messages, newest first, so a reconnection costs
  the same whatever a group's age; an older message keeps the last tally its author heard.
  The bubble shows the number instead of a tick, because a single tick in a group would mean
  "the host has it" -- true the moment it is sent, and nothing about anyone reading it.
- **The chat list shows conversations that have no messages** (M4 §4.5). `observeSummaries` is
  no longer `FROM chat_messages`: it unions in every `Topic` and `Group` row, because those
  exist by being *made*. A direct chat is deliberately left out -- its row is created lazily by
  a flag, and muting someone you have never spoken to should not conjure a thread. Every
  aggregate is `COALESCE`d, since for an empty conversation each is over no rows at all.
- **Navigation:** string routes (`presentation/navigation/Routes.kt`), wired in
  `composeApp/.../App.kt`. The start destination is `conversations`; on wide screens the list
  is a pane beside the NavHost instead. A topic opens its person's chat screen with
  `?topic=<id>` (M2).

## Database rule

**No migrations.** A schema change is a version bump in `ChatDatabase`, and Room wipes and
recreates the database. **A release build refuses to open the database at all** -- the F0
tripwire in `createDatabase` (2026-12-28). It is inert today, because every build is a debug
build; it exists so that deferring the migration chain cannot be forgotten, rather than relying
on a TODO. Do not get past it by passing `isDebug = true` from anything that ships. Do not write `Migration` objects. Tests seed their own data. This
is a deliberate decision with a **release gate** (F0): before any install outside the two
test phones, the current schema becomes v1 and a real migration chain starts. See
`ChatDatabase.kt` and the roadmap.

## Patterns

**Add a screen:**
1. `presentation/<feature>/` → `XUiState` (data class), `XViewModel` (exposes `state: StateFlow`),
   `XScreen(state, callbacks…)` (stateless).
2. Register it in `di/SharedModule.kt`: `viewModelOf(::XViewModel)`, or
   `viewModel { params -> XViewModel(params.get(), get(), …) }` when it takes a route argument.
3. Add a `composable("route")` in `App.kt` that calls `koinViewModel<XViewModel>()` and
   `collectAsStateWithLifecycle()`.
4. Add a ViewModel test in `shared/src/commonTest/` using fakes (see `DeviceViewModelTest`).

**UI conventions** (theme, accessibility, layout):
- Colours come from `MaterialTheme.colorScheme` or `BluechatTheme.colors` (bubbles, status,
  star, warning) — never a literal `Color(0x…)` in a screen. A new colour pair goes into
  `ThemeContrastTest`, which holds text to 4.5:1 and graphics to 3:1 in light and dark.
- Icons are Material icons (`compose.materialIconsExtended`), not emoji. An icon-only button
  needs a `contentDescription`; a decorative icon next to text gets `null`.
- Status is never colour alone: a dot sits next to words (`StatusLabel`), or carries a
  description. Spoken wording that is not on screen lives in `presentation/a11y/Descriptions.kt`,
  with tests.
- Reuse `presentation/components/` (`BackButton`, `StatusBanner`, `EmptyState`,
  `SectionHeader`, `FavouriteButton`, …). A screen file holds the screen; parts of it that are
  a distinct thing on screen get their own composable (and file, if they are big).
- A long-press menu is also offered as `customActions`; a selection row uses
  `selectable`/`toggleable` with the control's own `onClick = null`.
- On iOS an `ExtendedFloatingActionButton`'s text does not reach the accessibility label: name
  it with `semantics { contentDescription }`. Message bubbles are one element whose label is the
  whole sentence, so the UI tests match message text with `CONTAINS`.
- **iOS keyboard:** `MainViewController` sets `onFocusBehavior = DoNothing`, because the chat
  makes room with `imePadding`. The default (`FocusableAboveKeyboard`) pushed the whole window
  up as well, so the top bars were half off screen while typing and "Back" could not be tapped.
  A tap on the page (not on a control) puts the keyboard away: `Modifier.clearFocusOnTap()`
  (`ui/modifier/`, ported from newverse) sits once on `App`'s root. A new tappable thing must
  consume its gesture (`clickable`, `pointerInput` that consumes), or a tap on it closes the
  keyboard too.
- **iPad UI tests:** the list stays visible beside every screen, so a name can be on screen
  twice. Picker rows carry the test tag `pickerRow` (an accessibility identifier on iOS). iOS
  sees a flat tree, so tagging a container does not scope a query. A text marked as a
  `heading()` reaches iOS as "Other", not static text: match it by label. Every text
  field, single-line too, is a text view (`app.textViews`), labelled by its label/placeholder
  plus supporting text. Contact rows carry `contactRow`. Run the UI tests on
  the iPhone *and* the iPad simulator (`testTwoPaneKeepsListBesideChat` runs only on the iPad).
- Wide screens (≥ 700 dp) show two panes; see "Navigation routes" in `doc/plan.md`. Open things
  from the list with `popUpTo(Routes.CONVERSATIONS)` so they replace the right pane.

**Test behaviour between two phones:** add a case to `commonTest/.../e2e/TwoPhoneConversationTest`.
`testing/SimulatedDevice` is a full app stack (real coordinator, repositories and ViewModels over
in-memory DAOs) and `data/ble/simulated/SimulatedBle` (commonMain) links devices with the real wire format. Give devices a
scope on the test scheduler, not `backgroundScope`, which `advanceUntilIdle()` does not drain.
A passing e2e test still does not prove the radio side; say so.

**Platform-specific code:** use an interface in `domain/repository/` with implementations
bound in `AndroidModule` / `IosModule`. Use `expect/actual` only for small stateless helpers
(`MtuNegotiation`, `TimeFormatter`, `BleLog`).

**Debug-only behaviour:** check `com.bluechat.util.isDebugBuild` (shared `BuildConfig.DEBUG` on
Android, `Platform.isDebugBinary` on iOS). Do not add BuildKonfig or flavors for this.

**Errors from background parts** (message intake, server, client) reach the chat list's
banner through their `lastError` flows; screens get the coordinator's as `MessageIntake`.

**Bluetooth on/off has one source: `BluetoothRadio`** (`RadioState`, error pass 2026-12-07).
Android: `AndroidBluetoothRadio` (`ACTION_STATE_CHANGED`); iOS: `IosBluetoothRadio` (a
state-only `CBCentralManager`); demo mode and tests: `FixedBluetoothRadio`. Screens show
`RadioState.problem` ahead of the server's and client's errors (intake still outranks it), so
the message goes by itself when the radio is back. Servers and client do **not** report "Bluetooth
is off" themselves any more: the server goes to `ServerState.WaitingForBluetooth`, the client's
reconnect waits without spending attempts. Do not add a sixth way of finding out. An error a
producer reports must say what retires it: `PeripheralServerCore` withdraws its own messages
through `retractError` (compare-and-set, so it never clears someone else's).

## Traps

- **iOS state restoration needs the manager back during launch.** Kotlin starts in
  `AppDelegate.didFinishLaunchingWithOptions` (not `iOSApp.init`), which passes the
  `bluetoothPeripherals` launch option to `initKoin`; `IosBlePeripheralServer.onAppLaunch`
  recreates the manager under `RESTORE_IDENTIFIER` (never change it). The restored links skip
  the handshake through `LinkMemory`, but only those CoreBluetooth reports still subscribed.
- **Kotlin functions starting with `init` are renamed for Swift.** Kotlin/Native exports
  `initKoin()` as `doInitKoin()`, because Objective-C reserves the `init` prefix. Check the
  generated `ComposeApp.h` when Swift can't find a Kotlin symbol.
- **Test names must be legal on Kotlin/Native:** no `,`, `(`, `)`, `.`, `:` and the like in a
  backtick name, or the iOS test build fails (it did, unnoticed, until M3). Use ` - `. A `"` is
  not an error but warns, because it cannot be a filename on Windows: name the keyword instead
  of quoting it.
- **`advertisement.identifier.toString()` is not redundant, whatever Android says.** kable's
  `Identifier` is a `String` on Android and a `Uuid` on Apple, so the Android compiler calls the
  conversion redundant in *common* code and dropping it breaks the iOS build. The one warning
  this project leaves standing; there is a comment at the call site.
- **On Linux `:shared:iosSimulatorArm64Test` is SKIPPED, and still prints BUILD SUCCESSFUL.**
  It needs a Mac and a simulator; here it writes no `test-results` directory at all, so reading
  that line as "the iOS tests pass" is reading nothing (2026-12-26). What *is* worth running on
  this machine is `compileTestKotlinIosSimulatorArm64`, which the test task runs first: it
  compiles `commonTest` for Native and so catches an illegal test name, which
  `compileKotlinIosSimulatorArm64` never will, because that compiles only main sources. Run it
  after adding a test, not just after touching `commonMain`.
- **Never pass a Kotlin `String` to `NSLog` as a `%@` vararg.** It is not bridged and crashes
  with SIGSEGV. Format the string in Kotlin and escape `%` (`BleLog.ios.kt`).
- **A test fake that encodes with a constant message id loses messages.** The `Reassembler`
  drops a message id it has just completed, so a fake's Hello, profile and text all at id 0
  arrive as the Hello alone. Count the ids (`nextMessageId = { n++ }`).
- **The client writes its Hello before it has subscribed to notifications.** A server, or a
  fake one, must hold a profile it owes until the client subscribes, and send its own Hello
  first (`PeripheralServerCore.clientSubscribed`).
- **Endless ticker flows hang `advanceUntilIdle()`.** `PresenceTracker` re-evaluates every
  5 s. Tests construct it with `tickMillis = 0`, which evaluates once.
- **Don't hard-code `JAVA_HOME` in the Xcode build phase.** It used to point at a Homebrew
  path from another machine. The phase now falls back to Android Studio's JBR.
- **Verify iOS changes with `xcodebuild`.** `compileKotlinIosSimulatorArm64` doesn't compile
  the Swift side or link the framework, so it missed both issues above.

- **Never rename the phone's Bluetooth adapter.** The display name goes over the wire in
  `Envelope.Profile`. The advertisement carries only the service UUID, because a 128-bit UUID
  leaves no room for a name in the 31-byte budget. Our display name goes in the scan
  response instead: service data under our UUID on Android, the local name on iOS
  (`AdvertisedName`, M1; defects #7, #9, task B4).
- **The GATT *server* does not reliably get `onMtuChanged`.** On Android 17 it never fired,
  although the central's `configureMTU(517)` succeeded, so the server framed every
  notification at the 23-byte default and server→client messages silently vanished
  (defect #15). `AndroidBlePeripheralServer` therefore also infers the MTU from the size of
  inbound writes (`learnMtuFromWrite`), raising it only. Do not go back to trusting the
  callback alone.
- **Notify one frame at a time and wait for `onNotificationSent`.** A fixed pause between
  frames is a guess, and it lost frames mid-message. `PeripheralServerCore` serialises sends
  so frames never interleave, and `AndroidBlePeripheralServer.notifyFrame` uses the API 33+
  `notifyCharacteristicChanged(device, characteristic, confirm, value)` — which returns a
  status rather than a bare boolean — and waits for the acknowledgement before returning. A
  send that cannot be handed to the stack throws, so the chat screen can mark the message
  `Failed`; before, every send reported `Sent`.
- **The GATT server watches the adapter itself.** Android tells a GATT server *nothing*
  when the radio is switched off, and sends no `onConnectionStateChange` for the clients lost
  with it, so the server used to sit there advertising nothing, still listing a client, saying
  "Advertising" — and never came back (defect #17). `AndroidBlePeripheralServer` follows
  `BluetoothRadio.state` for its whole life (it used to have its own `ACTION_STATE_CHANGED`
  receiver): off releases the radio and drops the clients through the core, on re-advertises
  if `shouldAdvertise`. iOS needs none of this — `peripheralManagerDidUpdateState` already does
  it. Do not make the server's state depend on a GATT callback arriving. The central's
  reconnect waits for the radio without counting attempts (error pass), so a long outage no
  longer needs a manual reconnect; five failed attempts *with the radio on* still give up.
- **A frame may never exceed 512 bytes, whatever the MTU says.** `MTU - 3` is 514 at the 517
  we negotiate, but the Bluetooth spec caps an attribute value at 512 octets, so a frame
  filled to 514 is rejected by the stack. Only a message needing a second frame fills one
  completely, so short messages worked and everything past ~125 characters failed with
  nothing reaching the peer — and the write *threw* instead of timing out, so the link stayed
  up and looked healthy (defect #22). `frameSizeFrom` caps at `MAX_ATT_VALUE_SIZE`; do not
  remove it.
- **Don't read kable's MTU state right after `requestMtu`.** `onMtuChanged` unblocks the
  channel `requestMtu` awaits *before* it stores the value, so `maximumWriteValueLengthForType`
  can still read `null` and hand back 20 usable bytes — for the life of that link, since
  nothing re-reads it (defect #18). `requestLargeMtu()` therefore *returns* the agreed MTU and
  `frameSizeFrom` takes the larger of that and the reported maximum. Do not go back to reading
  one source.
- **Never decide a peer's BLE role from the live client list.** It is right only while the
  peer is connected, and the chat list has to be right the rest of the time too: a client of
  ours that had stepped away used to open the *central-role* chat, which has no link to it and
  never will, so every reply queued forever (defect #19). The role is recorded on the contact
  when a connection comes up — `IncomingMessageCoordinator` already knows it, both sides
  announce themselves immediately — and `isServerSide` reads that, falling back to the live
  list only for a peer we have never connected to. `ServerChatViewModel` never produces
  `Queued`, so a queued message on the server side still means the wrong screen is open.
- Android ≤ 11 needs the legacy `BLUETOOTH`/`BLUETOOTH_ADMIN` permissions and Location on to
  scan. Do not remove the legacy manifest entries (defect #1).
- **A radio switched off does not test the write deadline.** Turning the peer's Bluetooth off
  makes the stack report a prompt disconnect (`dropped: Unknown(status=21)`), so a write fails
  fast and the 5 s deadline never fires. To exercise it, freeze the *server's app process*
  (`adb shell run-as com.bluechat kill -STOP <pid>`, resume with `-CONT`): the link stays up,
  but nothing calls `sendResponse`, so the central's write goes unanswered. `dropped: null` in
  the log means we dropped the link ourselves. The deadline can also mark a message `Failed`
  that the peer did receive, so D2 tap-to-retry needs de-duplication on `messageUuid`.
- **Closing the GATT server tells the clients nothing.** `close()` releases our handle, and the
  *central* owns the ACL link, so a stopped server left its clients polling RSSI and showing
  "Connected · Signal excellent · Encrypted" for minutes — until a send failed with
  `Service ... not found` (defect #23). `stopAdvertising` now calls `cancelConnection` per
  client *before* closing (never from `onAdapterOff`: the binder is dead by then), and
  `KableCentralController.watchServices` drops a link whose peer stops offering our service,
  which makes it an ordinary drop and hands it to the reconnect. The client half needs
  **API 31** (`onServiceChanged`); below that the stack confirms the indication but never
  surfaces it, so a send failure is still the only hint. Only a non-null `services` list counts
  — it is null until discovery runs.
- **Never dial a remembered BLE address.** A random address rotates on every radio cycle, and
  an *established* connection keeps the one it was made with, so several addresses for one peer
  are live at once and a stored `lastTransportId` can belong to nobody — 30 s per attempt,
  reaching a peer that is advertising perfectly well, with the server seeing nothing
  (device session 2026-12-26). `KableCentralController` resolves the target at the moment of
  dialling: an address counts only while the peer is **still advertising it**, and otherwise
  M1's advertised name picks the address to try (`PeerAddressResolver`, roadmap decision E2).
  Pass the identity you want — `connect(deviceId, advertisedName)` — because after a restart
  nothing has been seen at the stored address. The name is a hint for *finding* a peer, never
  a claim about who answered: the handshake decides that. A `connect` that cannot reach its
  address must also leave an existing link alone, state included — refusing a peer who was
  never there used to take down the conversation in front of the user.
- **A chat route argument is a conversation id, not an address.** `chat/{deviceId}` carries
  `conversation.conversationId`, which is the peer's stable id as soon as one is known, and a
  transport address only when the chat was opened straight from the picker. Anything that
  talks to the radio from a chat screen must resolve the address first (the contact's
  `lastTransportId`); handing a peer id to `BleController.connect` matches no advertisement
  that will ever arrive, and fails with "Device is no longer in range".
- **An error nobody retires stays up for good** (defects #20, #21). Both were fixed, and the
  error pass made the radio's message derived rather than latched, but every producer's
  `lastError` is still a latch. When adding an error path, decide what retires it (the cause
  going away, not the next unrelated success) and test that it does.
- **Android silently degrades an app that starts more than five scans in 30 seconds** to an
  opportunistic scan: no error, no results. `setScanHold`'s grace period handles normal
  navigation; when testing, leave the picker open for 30 s before believing "nothing found".
- Never swallow errors in `catch {}` on BLE flows. Report them through `lastError`
  (defect #5).
- Bonded Android devices can serve a stale GATT cache, which shows up as "service not found".
  Toggling Bluetooth does not clear it; unpairing does.
- `compose.xxx` dependency accessors are deprecated but necessary. Direct Maven coordinates
  for Compose MP Material3 do not resolve.
- `kotlin.uuid` and `kotlin.time.Clock` are opted in globally in `shared/build.gradle.kts`.

## Docs upkeep

When a roadmap task is finished, update its status line in `doc/roadmap.md` (and the
"Done so far / Next" summary at the top). Update `doc/plan.md` Part 1 if routes, tables,
wire format or platform boundaries changed, and add an
entry to the Decisions log if a design choice was made. Record defects found on a device in
`doc/device-test-findings.md` with the same structure as the existing entries: where, root
cause, fix, re-verified.

**The things that actually went stale** (found in a doc pass on 2026-12-28, after four
milestones' worth of drift), so check these by name rather than trusting that a commit
remembered them:

| When you… | Also update |
|---|---|
| finish or start a milestone | **the status paragraph at the top of this file** — it said "M4 and M6 are still proposals; do not describe them as existing" while both were built and on phones, which misinforms every session that reads it first |
| add an envelope | the table in `plan.md` §Wire protocol *and* the envelope list in this file. Five had accumulated unlisted |
| add a capability | the "Announced so far" list in both files. Two were missing |
| bump the schema | the version **and** the table list in `plan.md` §Database (it said 12 at schema 16, and four tables were missing) |
| add or remove a route | the tree in `plan.md` §Navigation routes. It still documented `server/chat/{clientId}`, which M4 deleted |
| leave something knowingly unfixed | the table under "Open, and deliberately not fixed" in `device-test-findings.md`. It is **not** at the end of that file — sessions are appended after it |
| change the test count | this file's build line *and* roadmap F3, which also names how many files and which source sets |

A status line is worse than no line when it is wrong: "not device-verified" sat on F1 long
after every device session had been exercising it, and "no test opens a real Room database"
sat in the roadmap after four Robolectric DAO classes began doing exactly that. When a claim
like that is found to be stale, say what *is* true and what is still genuinely untested,
rather than deleting the caveat.
