# F1 — End-to-end encryption of a link

**Status:** implemented 2026-12-07 on branch `m3-identity-keys`. Unit-tested on both crypto
providers; not device-verified. Builds on M3 (`design-identity-conversations.md` §5): the signed handshake
already proves *who* is at the other end; F1 makes what they say unreadable to anyone else,
including a phone in the middle that relays both handshakes.

## 1. What it protects, and what not

- **Protected:** the content of everything after the handshake on one link — texts, read
  receipts, typing — against anyone listening to the radio, and against a phone in the middle,
  which can no longer swap in its own key exchange without breaking a signature.
- **Forward secrecy per link:** the keys come from ephemeral X25519 keys made for that link and
  never stored. A stolen identity key later does not open recorded traffic.
- **Not protected:** that two phones talk, when, how much, and the display names (the `Profile`
  stays plaintext: it is signed, and the name is in the advertisement anyway). Messages are
  stored in the clear in each phone's database, as before. Group messages relayed by a server
  (M4) are per-link sealed only: the host can read them.

## 2. The handshake, extended

M3's handshake, unchanged in shape:

```
A → B   Hello(peerId A, nonce A, ephemeralKey A)       ← new optional field
B → A   Hello(peerId B, nonce B, ephemeralKey B)
A → B   Profile(..., capabilities ∋ "sealed", signature by A)
B → A   Profile(..., capabilities ∋ "sealed", signature by B)
```

- `Hello.ephemeralKey`: a fresh X25519 public key, 32 bytes, base64url. An M3 build ignores
  the unknown field, so the Hello stays readable to it.
- **When both Hellos carried a key**, each signature covers both ephemeral keys as well
  (transcript context `bluechat-handshake-v2`, the verifier's key then the signer's, each
  length-prefixed, after M3's fields). The signer's identity is thereby bound to the key
  exchange: a relay that swaps either ephemeral key breaks the signature.
- **Downgrade.** A relay that strips one Hello's key makes the two sides disagree on the
  transcript version: the signature fails and the link is refused. A relay that strips both
  leaves a v1 transcript — but each profile's *signed* capabilities say `sealed`, and a peer
  that can seal and sent no key is refused as a downgrade. So a link between two F1 builds is
  sealed or refused, never quietly plaintext.
- **An M3 build** (verified, no `sealed`) still gets in, unsealed. The chat says "Not
  encrypted". Like D4 for pre-M3 builds, this holds until F0 (**D8, proposed**).

## 3. Keys

```
shared  = X25519(own ephemeral private, peer ephemeral public)
keys    = HKDF-SHA256(ikm = shared,
                      salt = "bluechat-f1-v1",
                      info = lo(ephA, ephB) ‖ hi(ephA, ephB), length 64)
key(lo) = keys[0..32]   key(hi) = keys[32..64]
```

Each side sends under the key named after its *own* ephemeral key's place in the sorted pair,
and receives under the other. Sorting the two public keys needs no notion of client or server,
so the gate stays the same in all three transports. An all-zero shared secret (a low-order
point) is refused.

## 4. On the wire

A new envelope, sent only on a sealed link, for everything but `hello` and `profile`:

```json
{"type":"sealed","senderId":"<own id>","seq":7,"box":"<base64url nonce‖ciphertext‖tag>"}
```

- `box` is ChaCha20-Poly1305 over the JSON of the inner envelope, with a random 96-bit nonce
  (fresh keys per link, so random nonces are far inside their bound) and `seq` as associated
  data.
- `seq` counts per direction from 0. The receiver keeps a 64-wide window and refuses a `seq`
  it has seen or one older than the window: replay protection without requiring that frames of
  two messages sent at once arrive in the order they were sealed.
- The outer `senderId` is only routing; the gate binds the *inner* envelope's `senderId` to the
  link's peer, as in M3.
- An M3 build never receives `sealed`: we seal only for a peer whose signed profile announced
  the `sealed` capability (CLAUDE.md: "never send a peer what its build cannot receive").

## 5. Who does what

- **`LinkGate`** owns the session, as it already owns the handshake: it makes the ephemeral
  key, puts it in `hello()`, derives the keys once the peer's signed profile verifies, and
  offers `seal(envelope)` / opens `sealed` in `admit`. On a sealed link it refuses any
  plaintext envelope other than `hello`/`profile` (an identity failure: someone is injecting).
- **The transports** call `gate.seal(...)` on everything they send after the handshake: the
  server core's `send`, `KableCentralController.writeEnvelope`, and the simulated client.
  Nothing else changes in them.
- **`PeerProtocol.CAPABILITIES`** gains `sealed` in the same change.
- **The chat's top bar** says "Encrypted" (verified and the contact supports `sealed`),
  "Not encrypted" (verified, M3 build) or "Unverified" (pre-M3).

## 5a. Sends wait for both profiles

M3 let a side send once *its own* profile was out. The peer's ephemeral key is trusted only
once the peer's signed profile verifies, so now every transport also waits for that
(`peerAdmitted`), sealed or not: a plaintext message to a peer whose key a relay stripped would
otherwise go out just before the signature check fails.

## 5b. iOS state restoration

A server relaunched by iOS resumes its clients' links without a handshake (`LinkMemory`).
Without the keys it could not open the very write that woke it, so a remembered link also holds
both directions' keys and an **epoch**: the resumed process counts from `(epoch + 1) << 32`,
above anything sent before. They are forgotten with the link. `IosLinkMemory` keeps them in the
Keychain like the identity key (after first unlock, this device only; review pass, 2026-12-07).
The receive window starts
empty after a relaunch, so one frame recorded before it could be replayed once; a replayed
text carries a message id the receiver already has.

## 5c. Review pass (2026-12-07)

- **A replayed profile reset the replay window.** A second copy of the peer's signed profile
  still verifies against our nonce, and was taken: the session was derived again with an empty
  window, so every earlier sealed message could be played in once more. A signed profile is now
  accepted once per link (the handshake never sends two).
- **Unreadable remembered keys** used to resume a link unsealed, where each side refuses the
  other. Such a link is no longer resumed.
- **Session keys moved from NSUserDefaults to the Keychain.**

## 6. Tests

- RFC 7748 X25519 and RFC 8439 ChaCha20-Poly1305 vectors on both providers (BouncyCastle on
  Android, CryptoKit on iOS), as for Ed25519.
- `LinkGate`: two gates seal and open both ways; tampered box, replayed and too-old `seq`,
  plaintext on a sealed link, a stripped key on one side, on both sides (downgrade), and an M3
  peer without keys (unsealed, still admitted).
- The two-phone e2e suite runs sealed end to end; a server and a client test check that
  what goes on the wire after the handshake is `sealed` only.
