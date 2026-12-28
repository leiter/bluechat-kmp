# Design: identity, conversations and protocol versions

**Status:** proposal of 2026-12-03. **M1–M5 are implemented** (2026-12-04 to 2026-12-28; each
has an "As built" note), and so is **M6 step 1**, yes/no votes, which has its own design in
`doc/design-m6-votes.md`. The rest of M6 -- estimation, games, leaving a group -- is not.
M4 and M5 are hardware-verified on three phones; none of M4 or M6 has run on iOS. Open
questions are marked **Decide** and collected at the end.

**Why now:** three things the app wants next all rest on the same foundations:
- moving to a new phone (identity and data portability);
- trusting who is on the other end (F1);
- chat features such as votes, estimation and games.

Each of them changes what is stored and what goes over the air. Under the current rule
(*schema changes wipe, never migrate*, see the roadmap's Decisions) that is cheap. After F0,
when real installs exist and a migration chain starts, it is expensive. **This work belongs
before F0.**

**Order of the parts:** protocol versions, then conversations, then identity, then
portability, then the interaction framework. §8 explains the order.

---

## 1. Where we are

| What | Today | Where |
|---|---|---|
| Identity | A random UUID per install, created on first launch and never shown | `AndroidAppPreferences` / `IosAppPreferences` → `localPeerId` |
| Proof of identity | None. `Envelope.Profile(senderId, displayName)` is believed as sent | `KableCentralController`, `PeripheralServerCore` |
| Conversation | *Is* the peer: the conversation id is the peer id, plus the literal `broadcast` | `ConversationEntity` doc, `ConversationDao.observeSummaries()` (`GROUP BY m.deviceId`) |
| Messages | `chat_messages.deviceId` holds the peer id (the name is from before peer ids existed). No sender column, no conversation column | `ChatMessageEntity` |
| Outbox | `pending_messages.deviceId`, the same peer id | `PendingMessageEntity` |
| Wire | `text`, `profile`, `read`, `typing`. None carries a conversation id | `Envelope.kt` |
| Old and new builds | An **unknown message type** is dropped silently (`ProtocolCodec.decode` returns `null`). An **unknown field** is ignored (`ignoreUnknownKeys`). No version is exchanged | `ProtocolCodec.kt` |
| Group | One group per host phone (E3: asymmetric roles). The host sends its own messages to all clients and mirrors what clients send it into its `broadcast` thread. **It relays nothing between clients**, so clients never see each other. A client files the host's group messages under its 1:1 chat with the host | `PeripheralServerCore.sendToAll`, `IncomingMessageCoordinator` (server-role mirror) |
| Platforms | Android minSdk 24, iOS 16 | `libs.versions.toml`, `project.pbxproj` |

---

## 2. Goals and non-goals

**Goals:**
1. A peer can tell which build it is talking to, so new features fall back instead of
   messages silently vanishing.
2. A conversation has an id of its own. There can be several with the same person, and
   several groups.
3. An identity that the device can **prove**, and that is the same value everywhere it is
   stored.
4. Moving to a new phone keeps the identity, and with it every contact's history with you.
   It can keep your own history too.
5. A base that votes, estimation and games plug into without touching the transport again.

**Non-goals:**
- **One identity on two devices at the same time.** That is sync: ordering, conflicts and
  catch-up between your own devices. BLE without a server makes it much harder. Export and
  import move an identity; they do not share it.
- **Encryption of message content.** That is F1 and builds on §5. This design leaves room for
  it without doing it.
- **Symmetric peers.** E3 stands: a group lives on a host phone in Server Mode.
- **Relaying through third phones (mesh).**

---

## 3. Protocol versions and capabilities

**Implemented (M1, 2026-12-04).** See `PeerProtocol`, `Envelope.Profile.announce` and
`Contact.supports`. The device picker's pre-connect name (`AdvertisedName`) shipped with it.

The smallest part, and the one everything else needs.

```kotlin
@SerialName("profile")
data class Profile(
    override val senderId: String,
    val displayName: String,
    val protocol: Int = 1,                     // absent on today's builds, read as 1
    val capabilities: Set<String> = emptySet(),
) : Envelope
```

- `protocol` changes only when a change would be **misread** by an older build, not when
  something is merely added.
- `capabilities` names what this build can receive, for example `conversations`, `signed`,
  `interaction.vote` and `interaction.estimate`.
- **Store them per contact** (`contacts.protocol`, `contacts.capabilities`), because sending
  is often decided while the peer is offline (the outbox).
- **Rule:** never send something to a peer that has not announced it can receive it. Send a
  readable fallback instead: a vote goes to an old build as the text "📊 Vote: Pizza
  tonight? (update Bluechat to answer)", or the action is unavailable. This matters most for
  §4, because an old build *ignores* an unknown `conversationId` field and would file the
  message in the 1:1 chat without complaint.
- The demo contact and `SimulatedBle` announce the current set, so the UI tests and e2e tests
  exercise the new paths. Add an e2e case with an "old build" device that announces nothing.

---

## 4. Conversations with an id of their own

### 4.1 Kinds and ids

| Kind | Id | Who creates it |
|---|---|---|
| `direct`: *the* chat with a person, what exists today | Derived, so both sides know it without a message: `"d:" + hash(sort(peerA, peerB))` | Nobody; it exists once there is a message |
| `topic`: an extra chat with the same person ("Holiday planning") | Random UUID | Either side; announced with `conversation` (§4.3) |
| `group`: several people, hosted by a phone in Server Mode | Random UUID | The host |

- The existing `broadcast` thread becomes one `group` with a real id. A host can then have
  several groups ("Team", "Family") on one advertisement, each with its own members.
- **Decided (D1, 2026-12-04): topics are in.** Several chats with the same person, each
  with a title. Mechanically a topic is a conversation whose member list is those two
  people. Unlike a group, either side can create one, not only a host. The schema and the
  wire carry all three kinds from M2. Creating topics in the UI comes in M4, with groups.

**As built (M2, 2026-12-07):**
- **The direct chat's id is the peer id, locally**, not the hash proposed above. The wire never
  carries it (no id means "the direct chat with the sender"), so both sides don't need to
  derive the same value, and every existing key stayed valid.
- **The `broadcast` thread keeps its id until M4**, when groups get real ids and members.

### 4.2 Wire

Every envelope that belongs to a conversation gets an optional id:

```kotlin
data class Text(senderId, messageId, sentAt, body, val conversationId: String? = null)
data class ReadReceipt(senderId, messageId, val conversationId: String? = null)
data class Typing(senderId, isTyping, val conversationId: String? = null)
```

- `null` means the `direct` chat with the sender. That is exactly what today's builds send,
  so they stay compatible in both directions as long as §3's rule holds.
- `messageId` stays sender-assigned and becomes unique per `(conversationId, senderId)`,
  which is what de-duplication uses.

### 4.3 A new envelope for conversation changes

> **As built (M4, 2026-12-27/28).** The envelope shipped as `@SerialName("conversation-update")`
> carrying only `conversationId` and `title`: naming is the only change it makes. **Only an
> owner names its own conversation** -- the owner is the link's peer, never a name off the
> envelope, and `nameTopicOwnedBy` matches on `ownerId` *and* `kind = 'Topic'`, so a peer can
> neither rename a topic of ours nor reach a group through that door. An update for a topic we
> have not heard of creates it, so a name can arrive before the first message.
>
> **Membership changes needed no envelope at all.** A group's `GroupInvite` already carries the
> whole membership and `insertMembers` ignores a conflict, so a member's copy *grows* when a
> fresh invite names somebody new, and the host announces to **everyone** rather than only the
> newcomer -- a group message is accepted from a member and nobody else, so a member who never
> hears the new membership treats the newcomer as an outsider. Membership only grows; removing
> somebody is leaving, which M6 has not built.

```kotlin
@SerialName("conversation")
data class ConversationUpdate(
    override val senderId: String,
    val conversationId: String,
    val kind: String,            // "group" | "topic"
    val revision: Int,           // increases with every change; a receiver keeps the highest
    val title: String,
    val members: List<Member>,   // peer id + name as the owner knows it
    val ownerId: String,         // the host for a group, the creator for a topic
) : Envelope
```

- **Only the owner changes a conversation.** Members can *leave*, which is a message to the
  owner, who then sends the new revision. This avoids merging concurrent edits, which BLE
  without a server cannot do well anyway.
- With §5 in place, the owner signs the update. A relayed copy can then be checked by members
  who never talked to the owner directly.
- The owner sends it on change and again whenever a member connects, so a member who was
  away catches up.

### 4.4 Groups: the host relays

Today clients do not see each other. Proposal:

1. A client sends a group message to the host with the group's `conversationId`.
2. The host stores it and **forwards the unchanged envelope** to every other connected
   member. The `senderId` stays the author's (with §5, the author's signature too), so
   members see who wrote it and the host cannot rewrite it.
3. Members who are not connected **receive it on their next connection**. The client sends
   `Sync(conversationId, lastSeenSentAt)`, and the host sends what is newer. This is
   store-and-forward on the host phone only.
   **Decided (D3, 2026-12-04): the host holds group messages for offline members** and
   sends them on their next connection. Built in M4.
4. Read receipts in a group go to the host, which counts them. "Read by 3 of 5" becomes
   possible, and this also settles the deferred *read receipts from the server's Group
   Chat* item.

**Design note (2026-12-27): step 2 is wrong, and the relay cannot be built as written.**

Checked against the code before starting §4.4. Two claims in step 2 do not survive F1.

*"The host forwards the unchanged envelope."* It cannot. `LinkGate` mints one ephemeral
X25519 key **per link** (`LinkGate.kt:56`), so A→host and host→B are different sealed
sessions. The host must open A's envelope and re-seal it for each member. There is no
arrangement of the current handshake in which it does not, because members never talk to each
other and so never share a session.

*"The host cannot rewrite it."* It can, undetectably. `Envelope.Text` carries no signature --
only `Profile` does -- so nothing binds a body to its author once it leaves A's link.

And the relay as described would not work at all: `LinkGate.fromPeer` refuses any envelope
whose `senderId` is not the link's peer, and an opened `Sealed` ends in the same check. A
relayed message from A arrives on the **host's** link, so today every member's gate drops it.
§4.4 therefore requires changing the one rule the M3/F1 trust model rests on. That is the real
work in this section, and it is not optional.

**What we are deciding.** A hosted group means the host reads every message. That follows from
the topology, not from a weak choice, and no signature changes it. What a signature does change
is whether the host can *write*: forge a message from any member, or edit one in flight. Those
are different properties and the design conflated them.

**Proposal.**

1. `Envelope.Text` gains an optional `authorSignature`, sent only for a group message, over a
   length-prefixed transcript in `HandshakeTranscript`'s existing shape:
   context `"bluechat-group-message-v1"`, then `conversationId`, `senderId`, `messageId`,
   `sentAt`, `body`. `@EncodeDefault(NEVER)`, so a direct message stays byte-for-byte what
   today's builds send.
2. The gate's rule becomes: `senderId` is the link's peer, **or** the envelope carries a
   signature that verifies against `senderId`. This is not a hole in the rule -- a peer id *is*
   an Ed25519 public key, so verifying needs no key lookup and no prior contact with the
   author, and the guarantee it gives is end-to-end rather than hop-by-hop, which is stronger
   than what the link-peer rule gives. Unsigned foreign ids stay refused.
3. Membership stays the coordinator's job, as it already is for topics: the gate proves *who
   wrote this*, the coordinator decides *whether they are in this conversation*. Keeping that
   split is why the gate needs no idea of which conversations are groups or who hosts them.
4. A new capability, `groups`, so a group message never goes to a build that cannot verify it
   (§3's rule), added to `PeerProtocol.CAPABILITIES` in the same change.

**What the host can still do, with signatures in place:** read everything, drop a message,
withhold it from some members, replay one (bounded by the `(conversationId, senderId,
messageUuid)` uniqueness in §4.5), and -- being the owner -- change the member list. It cannot
forge or edit. `sentAt` is inside the signature, so it cannot backdate either.

**Therefore the UI must not reuse the direct chat's "Encrypted" badge for a group.** The link
is sealed, but the conversation is not private from the host, and a badge that says otherwise
would be a lie told by the app itself. A group needs its own wording, naming the host.

**Cost:** 64 signature bytes, 86 base64url characters, plus the field name -- roughly 100 bytes
on a group message only, against a 512-byte frame cap (see the frame trap in CLAUDE.md).

**Second note (2026-12-27): step 3 needs two things §4.5 does not have.**

Found the same way, on starting store-and-forward.

*The host cannot rebuild a relayable copy.* `chat_messages.timestamp` is when a message reached
*us*; the author's signature covers `sentAt`, the author's own clock, which nothing persisted. A
redelivery rebuilt from that table would carry the author's `senderId` with a signature that no
longer verifies, and the member's gate would refuse it. So `group_relay` keeps the author's
**envelope whole** -- which also means a field added to `Envelope.Text` later cannot drop out of
a redelivery and break the signature with no obvious cause.

*And a member cannot work out its own `since`*, for the same reason. Hence
`conversations.syncedUpTo`, a watermark that only moves forward: a message that arrives late
must not make the host repeat everything after it.

*Also:* `conversationFor` dropped **every** group message -- M2 built topics, and only a topic
was ever let through. The relay cannot deliver anything until membership is checked there, which
is where the first note said membership belongs.

`PeripheralServerCore` gets the relay and sync logic, with tests in `PeripheralServerCoreTest`.
The platform servers do not change: they still send one frame at a time.

### 4.5 Schema

A version bump, which wipes the database as usual:

```
chat_messages        id, conversationId, senderId, messageUuid, body, sentAt, receivedAt,
                     deliveryStatus, readAt                     -- deviceId removed
                     unique (conversationId, senderId, messageUuid)
conversations        conversationId PK, kind, title?, ownerId?, revision,
                     createdAt, isPinned, isMuted, isArchived    -- now created eagerly
conversation_members conversationId, contactId, role            -- PK (conversationId, contactId)
pending_messages     id, conversationId, recipientId, envelope JSON, createdAt, retryCount
contacts             + protocol, capabilities                   (+ §5: publicKey via the id)
```

- **C1 still holds:** preview, last time and unread count are computed, not stored. Only the
  join changes: messages are grouped by `conversationId`, and the title comes from the
  conversation, or for `direct` from the other member's contact.
- **C2 still holds:** the BLE role to use is a property of the *contact*
  (`lastReachedAsServer`). A conversation reaches its members through their contacts. A group
  is always reached through its host.

### 4.6 App

- **Routes:** `chat/{conversationId}` for everything, so `CHAT`, `SERVER_CHAT` and `BROADCAST`
  merge. The screen resolves members to transports. Two of the three chat ViewModels merge
  into one whose sending depends on the conversation's kind and on its members' roles. This
  is the "extract sending" refactor that E4 direct reply has been waiting for.

  **As built (2026-12-27).** `SERVER_CHAT` is gone and `ServerChatViewModel` with it;
  `ChatViewModel` serves both roles. `BROADCAST` still stands on its own, as planned -- the
  group relay is §4.4 and not built. Three pieces carry the merge: `ChatPeer` resolves who the
  screen is about (client list, then contacts, sticky); `Contact.reachedAsServer` carries the
  recorded role out of the database; and `MessageSender.sendToPeer` is the one place the role
  is turned into a send, with `reply` delegating to it. `ChatUiState.canDisconnect` replaced a
  `leavesConnection` flag passed in by the caller -- the caller had no way to know.
- **Notifications, deep links, `ConversationVisibility`:** already keyed on a value called
  `conversationId`; the value changes, the code mostly does not.
- **Chat list:** one row per conversation. A person with a direct chat and a topic gets two
  rows. The UI to create topics and groups comes after the plumbing (§8, M4).

---

## 5. Identity as a key pair

### 5.1 The id is the public key

- Each install creates an **Ed25519** key pair on first launch, replacing the random UUID.
- **The peer id is the public key**, base64url-encoded (43 characters). It is not a separate
  value that points at a key.
- With that, every stored peer id already *pins* the key: a contact cannot be quietly
  replaced by a different key under the same id. A new key is a new contact by construction.
- The id is 43 characters instead of 36. It stays opaque to the user; a short fingerprint is
  shown where a person compares keys (§5.4).
- **Decided (D2, 2026-12-04): the peer id is the public key itself**, not a hash. That leaves
  one value and one place for mistakes.

### 5.2 Handshake: prove it on every connection

Today `Profile` is sent and believed. New flow, both directions, on every connection:

```
A → B   Hello(protocol, capabilities, peerId = pubKeyA, nonceA)
B → A   Hello(protocol, capabilities, peerId = pubKeyB, nonceB)
A → B   Profile(displayName, sig = signA("bluechat-v2" ‖ nonceB ‖ pubKeyB ‖ displayName))
B → A   Profile(displayName, sig = signB("bluechat-v2" ‖ nonceA ‖ pubKeyA ‖ displayName))
```

- Each side signs the **other side's fresh nonce**, so a recorded handshake cannot be
  replayed. Until a valid `Profile` arrives, the link carries nothing else, and the
  coordinator does not create a contact or store a message.
- On a GATT link, both the server's writes and the client's notifications belong to one
  connection, so per-connection authentication is enough for 1:1 messages. **Relayed** group
  messages (§4.4) are different: the host could forge them, so each one carries its
  **author's signature** over `(conversationId, messageId, sentAt, body)`.
- **What this does not stop:** a phone in the middle that relays the whole handshake between
  two real devices. Stopping that needs a key exchange whose result protects the messages:
  an ephemeral X25519 exchange signed with the identity key, then ChaCha20-Poly1305. That is
  F1. The handshake leaves room for it; adding `ephemeralKey` to `Hello` is the start.
- A peer on a build before M3 is shown as "unverified". **Decided (D4, 2026-12-07):** they are
  let in until F0, with the label, and refused from F0.

### 5.3 Key storage and library

- **Library:** Ed25519 is in the Android platform crypto only from API 33, against our
  minSdk of 24. On iOS, CryptoKit is Swift-only, so Kotlin/Native cannot call it directly.
  A multiplatform library is therefore the simpler route. Candidates to compare before
  choosing:
  - a libsodium binding, which also covers X25519, ChaCha20-Poly1305 and Argon2 (needed by
    §6 and F1);
  - `cryptography-kotlin`, depending on its Ed25519 support per platform.

  **Decide** after a spike that signs on both platforms.
- **Android:** the Keystore cannot hold an Ed25519 key at API 24. The private key is stored
  encrypted with an AES-GCM key that lives in the Keystore (`EncryptedFile`, or the same done
  by hand).
- **iOS:** the Keychain, `kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly`, so it is not
  restored onto another device by an iCloud backup. Moving the identity happens only through
  §6, deliberately.

### 5.4 Seeing whom you talk to

- The contact screen shows a short **fingerprint**: the first bytes of a hash of the key,
  grouped, for example `3F7A 91C2 0B4E`. Two people side by side can compare it. Scanning a
  QR code instead can come later.
- If someone you know shows up with a *different* key under the same name, they appear as a
  new contact. That is what should happen, so nothing needs designing for it beyond a hint
  ("You already have a contact named Anna").

### 5.5 As built (M3, 2026-12-07)

- **Library (D6).** `cryptography-kotlin` 0.6.0: the JDK provider backed by BouncyCastle on
  Android (Ed25519 at API 24), CryptoKit on iOS. It covers X25519, ChaCha20-Poly1305 and
  HKDF too, which F1 needs, and PBKDF2 for §6 -- though on iOS not from CryptoKit, which has
  none, but from the library's second Apple provider (added 2026-12-28, see M5-1). The libsodium binding was the front runner, but its current
  release needs Kotlin 2.4, and `cryptography-kotlin` is the first release with Ed25519 at all.
  0.6.0 is built with Kotlin 2.3.20, whose klibs a 2.2 compiler cannot read, so the project went
  to **Kotlin 2.3.21** (KSP 2.3.15). kable is a composite build and keeps its own Kotlin 2.2.21.
- **The handshake is `LinkGate`** (`data/identity/`), one per link, in all three transports:
  the server core (per client), `KableCentralController` (per `Link`) and the simulated client.
  It is the flow of §5.2 without `protocol`/`capabilities` in `Hello`: those stay in `Profile`,
  which the signature covers. The signed transcript is length-prefixed: a context string, the
  verifier's nonce, the verifier's id, then the signer's id, name, protocol and capabilities.
- **No `signed` capability.** A build that sends a `Hello` is a build that signs. A peer is
  "verified" exactly when its id is a key, and the gate lets a key id in only through a
  signature; a build before M3 has a UUID id, which can never look like a key. So the contact
  needs no stored flag: `Contact.isVerified` follows from the id.
- **The gate also binds every later message to the link's peer.** Before M3 the `senderId`
  inside an envelope was believed as it stood. Now anything that is not the handshake is let
  through only after it, and only under the peer's own id.
- **Order on the wire.** The client writes its Hello before it has subscribed to notifications,
  so a server that is asked for its profile too early holds it until the client subscribes,
  and always sends its own Hello first. Sends wait up to 5 s for the handshake; a text that
  cannot wait fails rather than being dropped unseen by the other side.
- **Older builds.** They drop `hello` unread and send their unsigned profile as before. The gate
  accepts it (UUID id only), answers with our unsigned profile once, and the contact shows as
  "Unverified".
- **Keys.** Android: `AndroidIdentityKeyStore`, the raw key under AES-GCM with a Keystore key.
  A blob that cannot be opened (restored onto another phone) means a new identity. iOS:
  `IosIdentityKeyStore`, a Keychain item, after-first-unlock, this device only. It survives an
  uninstall, while the database does not.
- **Fingerprint.** The first 10 bytes of SHA-256 of the key, five groups of four hex digits.
  Contacts → a contact's menu → "Compare keys" shows theirs and ours. A contact named but not
  verified reads "Unverified" in its row.
- **Schema 12.** No table changed. The bump wipes every contact and chat keyed on a pre-M3 UUID.
- **Follow-ups (2026-12-07).** Settings shows your own key ("Your key"), so it can be compared
  before there is a contact. The chat's top bar says "Verified" or "Unverified" beside the
  connection status, derived from the peer's id like `Contact.isVerified`
  (`observePeerIdentity`). A contact whose name an *older* contact already has reads "You
  already have a contact named …" in its row (`ContactsUiState.olderNamesakeOf`); renaming
  either ends it.

---

## 6. Portability: moving to a new phone

### 6.1 What moves

| Bundle | Contents | Use |
|---|---|---|
| **Identity** | Key pair, display name | New phone; you are still you to everyone; your history stays behind |
| **Full** | Identity + contacts (with nicknames, favourites, blocks) + conversations + members + messages | New phone with your history |

- **Decided (2026-12-27): both.** Identity-only is what you want when a phone dies, and it is
  small enough to move as a QR code later; Full is what you want when you replace a working
  phone. `BundleKind` names the two, and the file's header says which it is, so the UI can tell
  the person what they are about to import before asking for a passphrase.

### 6.2 Format

- A file `bluechat-export-<date>.bluechat`, readable on both platforms and independent of the
  Room schema: a small header (`format: 1`, the creation time, the KDF parameters) and an
  encrypted body holding JSON.
  - **Key derivation:** ~~Argon2id~~ **PBKDF2-HMAC-SHA512, 210 000 iterations** (decision M5-1,
    2026-12-27). A minimum length of 12 characters is enforced, because the file holds the
    private key. The algorithm and the iteration count are written into the header, so raising
    either does not break an existing file.
  - **Body:** ~~XChaCha20-Poly1305~~ **ChaCha20-Poly1305** over the JSON, with the plaintext
    header as associated data — so the salt and the iteration count cannot be altered without
    the body failing to open. A 96-bit nonce is safe here: a freshly salted key encrypts
    exactly one body.
- The JSON has its own version and its own shape, with conversations, members and messages
  as plain records. A schema version bump therefore never breaks an old export, and an
  export from Android imports on iOS.
- **Import only into an empty app**, at first launch or after a reset. Merging into an
  existing history is sync, which is out of scope.

### 6.3 Transfer and the old phone

- **First:** export through the share sheet (Files, AirDrop, Nearby Share, a USB cable) and
  import from a file. This adds no new transport.
- **Later, perhaps:** phone-to-phone over the existing BLE link, using a one-time code shown
  on the old phone. It is slow for a long history but needs nothing else.
- **After an export the old phone still holds the key**, and nothing can stop that. The app
  says so and offers "Remove this identity from this phone". Two live phones with one
  identity work badly: both answer, and each sees half the messages. That is acceptable
  as a user error, not as a feature.

**As built (2026-12-27).** The offer appears only once an export has been written in this
session, so it can never destroy the only copy of a key. It asks for confirmation, then clears
the key store and every contact, conversation and message: an identity without its history is a
stranger holding someone's letters, and rows left behind would block a later import, which
measures emptiness by history. Because the identity is read once at startup, the removal — like
an import — ends in a screen state that offers nothing but a restart (`AppRestarter`).

**Corrected (2026-12-28).** On iOS neither half of that held. The share sheet counted as an export
the moment it opened, so the offer *could* have destroyed the only copy (#46); and since iOS
cannot restart itself, the old identity stayed connected behind a "Back" button (#48). Now only a
completed share counts, and `RunningIdentity` stops Bluetooth and replaces the whole app with
`StartOverScreen` on both platforms.

---

## 7. The interaction framework (votes, estimation, games)

Only the part that §3–§5 must make room for. Each feature gets its own short design when it
is built.

> **As built (M6 step 1, 2026-12-28): yes/no votes.** See `doc/design-m6-votes.md`. The
> envelope below gained two fields it could not do without: **`sentAt`**, because the relay and
> the ordering rules both need the author's own clock, and **`authorSignature`**, because a
> host relays an event exactly as it relays a message, so the receiver must be able to check
> who wrote it. With those it became `Envelope.Relayable` alongside `Text` -- which makes that
> interface a security boundary, since `LinkGate` admits a foreign `senderId` for anything in
> it that verifies. Events are kept append-only in `interaction_events` and folded by
> `VoteState`, a pure function, so every device reaches the same tally; a voter who changes
> their mind leaves both answers on record. `reveal` is not implemented: hiding answers is
> D7's question and belongs to estimation.

```kotlin
@SerialName("interaction")
data class Interaction(
    override val senderId: String,
    val conversationId: String?,     // same rule as Text
    val interactionId: String,       // UUID chosen by whoever started it
    val kind: String,                // "vote", "estimate", "game.<name>"
    val messageId: String,           // de-duplication, as for Text
    val event: JsonObject,           // kind-specific: start, answer, reveal, move, close
) : Envelope
```

- **State comes from the events**, the same way the chat list comes from messages (C1). Each
  kind is a pure function from the events received so far to state. It is easy to test with
  no Bluetooth at all, and every device arrives at the same result.
- **Storage:** one `interaction_events` table, and the chat shows one card per
  `interactionId` at the position of its start.
- **Capabilities** `interaction.<kind>` (§3). An old build gets the text fallback.
- **Hidden votes (estimation):** if every vote went to every member, everyone could read
  them before the reveal. Either:
  - the host holds votes and announces only "4 of 5 voted" until the reveal (simple, but you
    trust the host); or
  - each member first sends a hash of `(vote, salt)` and then reveals (no trust needed, two
    rounds).

  **Decide** when estimation is designed. The 1:1 case has only two people and barely needs
  hiding.
- **Games:** turn-based only, with small events (a move, not the whole board) and validated
  by the same pure function on every device, so a device sending an illegal move is ignored
  rather than believed. The game is rebuilt from events after a reconnect.

---

## 8. Order of work

Each step builds, passes the tests and can go onto the test phones on its own.

| | Step | Contains | Why here |
|---|---|---|---|
| **M1** ✅ | Protocol versions | §3: `protocol` and `capabilities` in `Profile`, stored per contact, fallback rule, e2e "old build" case | Small, and every later step depends on it |
| **M2** ✅ | Conversation ids, plumbing only | §4.2, §4.5, §4.6: schema, `conversationId` on the wire, topics received, stored and answered. **No new UI**; the app looks the same. *As built:* the group keeps `broadcast` and the chat ViewModels stay two (topics via `?topic=`); the `conversations` capability waits for M4. **Both were superseded by M4**: there is one chat screen now (§4.6), and the capability is announced | The biggest refactor; it is easiest while behaviour does not change. The e2e tests prove it |
| **M3** ✅ | Keys and handshake | §5: spike and library choice, key per install, the id is the public key, signed `Profile`, fingerprint on the contact screen. *As built:* see §5.5 | Changes every stored peer id. That is free under the wipe rule, and must happen before F0 |
| **M4** ✅ | Topics and groups for real | §4.3, §4.4: announce `conversations`, `ConversationUpdate`, topics created by either side, groups with real ids, relay through the host, signed relayed messages, several groups, the host holding messages for offline members (D3), UI to create topics and groups and manage members | Needs M2 (ids) and M3 (signatures for relayed messages) |
| **M5** ✅ | Export and import | §6: Identity and Full bundles, passphrase, import at first launch | Needs M3 (there is a key to move) and M2 (the shape of the data is final) |
| **M6** ◐ | Interactions | §7, with yes/no votes as the first kind; then estimation, then a game. *Step 1 (votes) is built and hardware-verified*, `doc/design-m6-votes.md`; estimation and games are not, and neither is leaving a group | Needs M1 (capabilities) and M2 (conversation ids); groups (M4) are where votes are most useful |

- **F0 comes after M5** -- in practice after M6's schema work too, since step 1 took the schema
  to 16. It is then the one that stays, and a migration chain starts from it.
- **F1** (encryption) can start once M3 is in; it continues the handshake.
- **The two-phone retest of the robustness batch comes before M1.** All of this runs on that
  transport.

---

## 9. Testing

- **Unit:** codec round-trips, including old-format input (no `conversationId`, no
  `protocol`); conversation id derivation (same on both sides); signatures and their
  rejection (wrong nonce, wrong key, changed name); the interaction reducers.
- **e2e** (`TwoPhoneConversationTest`, `SimulatedDevice`):
  - an old build next to a new one;
  - two conversations with one peer that never mix;
  - a three-device group through a host, with one member offline for part of it;
  - a device lying about its id is refused.
- **`PeripheralServerCoreTest`:** relay, sync and the per-member read count.
- **iOS UI tests:** the demo contact speaks the new protocol. Add a group created from the
  host and a vote once M6 exists.
- **On phones:** none of this proves anything about the radio, as always. The handshake adds
  a round trip per connection, so measure connect time on the test phones before and after M3.

---

## 10. Decisions

D1–D3 were decided on 2026-12-04, D4 and D6 on 2026-12-07, D9 on 2026-12-26, D10 on
2026-12-27, D7 on 2026-12-28 (marked **Decided** below). D5 was decided in the building of M5
(both bundle kinds shipped). D8 (F1) is proposed and implemented that way. **Nothing in this
table is open.**

| # | Question | Recommendation |
|---|---|---|
| D1 | Separate `topic` conversations with one person, or only groups (including a group of two)? | **Decided: topics are in**, either side can create one; UI in M4 |
| D2 | Peer id = the public key, or a hash of it? | **Decided: the key itself** |
| D3 | Group messages to members who are offline: host stores and forwards, or connected members only? | **Decided: the host holds them** and sends them on reconnect; in M4 |
| D4 | Unverified peers (old builds): allowed with a label until F0, or refused now? | **Decided: allowed until F0**, labelled "Unverified" |
| D5 | Export bundles: Identity and Full, or Full only? | **Decided: both**, and both shipped in M5 |
| D6 | Crypto library | **Decided: `cryptography-kotlin` 0.6.0** (BouncyCastle provider on Android, CryptoKit on iOS, plus the CommonCrypto-backed `apple` provider for PBKDF2). It needed Kotlin 2.3, so M3 moved the project to Kotlin 2.3.21. See §5.5 |
| D7 | Hidden answers: held by the host, or commit-reveal? | **Decided 2026-12-28: both, chosen per interaction.** The mode is a field of the *start* event, so every device agrees on the rules for that one interaction without negotiating, and a participant can see which is in force rather than trusting it. `host` is implemented; `commit` is specified and deferred. Named for **who can see early**, not for the reveal: both reveal once, at the end, so `REVEAL_ONCE` would be misleading. Throttling the host's fan-out is explicitly *not* on the wire. See `doc/design-m6-votes.md` §Reveal modes |
| D8 | F1: verified M3 builds (no `sealed`): allowed unsealed until F0, or refused? | Allowed until F0, labelled "Verified, not encrypted", as D4. Implemented that way; open to confirm. See `design-f1-encryption.md` |
| M5-1 | Argon2id and XChaCha20-Poly1305 are not available on both platforms. Take a new dependency, or use what is there? | **Decided: use what is there** — PBKDF2-HMAC-SHA512 at 210 000 iterations and ChaCha20-Poly1305. `cryptography-kotlin` 0.6.0 offers PBKDF2, HKDF and ChaCha20-Poly1305; CryptoKit has no Argon2id, so no JVM-side provider could have fixed iOS. **Corrected 2026-12-28:** this was wrong about iOS as it stood. The CryptoKit provider has no PBKDF2, so export and import could never work there (defect #45). iOS now also depends on `cryptography-provider-apple`, which has it; same library, same file format. PBKDF2 resists custom hardware less well than Argon2id, and that is the real cost; a hand-rolled or thinly-maintained Argon2id guarding a private key was judged the worse trade. The KDF is named in the header, so a later format can move to Argon2id without orphaning old files |
| D9 | A topic with a peer whose build predates M2: send it anyway, send it as prefixed plain text, or do not offer it? | **Decided: do not offer it.** M2 shipped topics on the wire without announcing or checking a capability, which §3's rule forbids. `conversations` is now in `PeerProtocol.CAPABILITIES`, `ConversationDirectory.createTopic` returns `null` for a peer that lacks it, and `MessageSender` refuses a topic send outright (the peer may have *downgraded* since the topic was made). A prefixed plain-text fallback was rejected: the peer's reply would come back with no id and land in the direct chat, so the thread would only half exist. M4's UI must hide the affordance for such a contact |
| D10 | A relayed group message: can the host be stopped from rewriting it? | **Decided: no, but it can be stopped from forging one.** §4.4 claimed the host "forwards the unchanged envelope" and "cannot rewrite it"; both are false under F1, because the host holds a separate session with each member and must open and re-seal. A hosted group therefore means **the host reads every message**, which follows from the topology and no signature changes. What was added is `authorSignature` on `Envelope.Text` (now on `Relayable`, so on `Interaction` too), signed over the author's own bytes and checked by the receiver against the key that *is* the `senderId` -- so the host cannot put words in a member's mouth, though it can still drop them. See the roadmap's M4 entry |
