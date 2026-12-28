# M6 step 1 — yes/no votes

The first interaction kind. §7 of `design-identity-conversations.md` fixes the frame — one
envelope, events, state as a pure function of them — and says each kind gets its own short
design. This is that design for `vote`.

Groups are where a vote is useful, so this works in a group from the start, which means the
host relays it. A vote in a direct chat or a topic works too and is the easier half.

## The envelope

§7's sketch, with one field added:

```kotlin
@SerialName("interaction")
data class Interaction(
    override val senderId: String,
    val conversationId: String?,     // same rule as Text: absent for the direct chat
    val interactionId: String,       // UUID, chosen by whoever started it
    val kind: String,                // "vote" here
    val messageId: String,           // de-duplication, as for Text
    val sentAt: Long,                // ADDED: see below
    val event: JsonObject,           // kind-specific
    val authorSignature: String?,    // ADDED: a group's events are relayed, like Text's
) : Envelope
```

`sentAt` and `authorSignature` are not in §7's sketch. Both follow from the relay: the spool
compares an author's clock against `Envelope.Sync.since`, and a relayed event could otherwise
be rewritten or invented by the host exactly as a relayed message could (D10). The signature
covers `sentAt`, so it cannot be moved either. Without these two a group vote would be
unorderable and unprovable, which is the case the feature exists for.

## Events

Three, as JSON objects. `type` names them; a `type` this build does not know is **kept and
ignored**, so a later kind of event does not make the whole vote unreadable.

| Event | Fields | Who may send it |
|---|---|---|
| `start` | `question` | Whoever starts the vote; `interactionId` is theirs |
| `answer` | `choice`: `"yes"` or `"no"` | Any member of the conversation |
| `close` | — | Only the vote's starter |

A vote is **not** owned by the conversation's owner. A topic's or group's name is the owner's
business because it describes the conversation; a vote is one person asking a question inside
it, and anyone in the conversation may ask one. What the starter does own is the vote: only
their `close` counts.

## State is a pure function of the events

`VoteState.from(events)`, as C1 derives the chat list from messages. Every device holds the
same events and so reaches the same state, and the whole thing is testable without Bluetooth.

The rules, each of which is a test:

- **The `start` may arrive after an answer.** A relayed event takes a different path from a
  direct one, and a member catching up receives a backlog in spool order. So events are not
  assumed to be ordered, and an answer to a vote whose question is not yet known is kept.
  Until the `start` arrives the state has no question and is not shown.
- **One answer per voter, and the last one wins.** Changing your mind is ordinary in a chat.
  Last by `sentAt`, the author's own clock, falling back to `messageId` so that two answers in
  the same millisecond settle the same way on every device.
- **An answer after the close is ignored**, by `sentAt` against the close's.
- **Only the starter's `close` counts.** Anybody else's is kept and ignored.
- **A voter is counted once in the tally and once in "who has voted".** The denominator is the
  conversation's membership, which the vote itself does not carry: a vote is a view over a
  conversation, not a thing with its own member list.

## Storage

One table, `interaction_events`, as §7 says — not one per kind.

```
interaction_events(
    conversationId, interactionId, kind, senderId, messageId, sentAt, event
)
```

Unique on `(conversationId, messageId)`, which is how a re-delivered event is dropped — the
same rule and the same reason as `chat_messages`, where the host's catch-up and D2's
tap-to-retry can both hand back something already filed. Per conversation, not globally.

This is a schema bump, so the database is wiped and recreated (the no-migrations rule).

## What is accepted

The same question the coordinator asks of a group's text, and in the same place: an event
naming a conversation is filed only if that conversation is known and the sender is a member
of it. The sender is the link's proven identity for a direct event, and the author's signature
for a relayed one. A vote event from outside the conversation is not stored at all — the
reducer never sees it, so it cannot be a rule the reducer has to get right.

## Capability

`interaction.vote`, announced in `PeerProtocol.CAPABILITIES` in the same change that teaches
this build to receive one. A peer that does not announce it is sent **a plain text message**
instead, so the question still reaches them and they can answer in words. That fallback is
what §7 means by "an old build gets the text fallback"; without it a vote in a group with one
old phone in it would silently exclude that person.

## Not in this step

- Hidden votes. §7 leaves the host-holds-them / commit-reveal choice (D7) to estimation, and
  a yes/no vote in a chat has nothing to hide: the point of asking is that people see the
  answers. Open votes also need no second round.
- Estimation and games.
- A closing time. `start` carries no `closesAt`: every device would have to agree on when it
  passed, and clocks here are only each author's own. Closing is an event, like everything else.

## Reveal modes (D7, decided 2026-12-28)

A yes/no vote is open: there is nothing to hide, and nothing below changes it. This is the rule
for **estimation**, which is the next kind and the first that needs concealment — when people
estimate, everyone revealing at once *is* the point, because a number seen early is a number
everyone anchors on.

**The mode belongs to the interaction, and is fixed when it starts.** It is a field of the
`start` event:

```json
{ "type": "start", "question": "How long?", "reveal": "host" }
```

Two reasons it sits there rather than being a setting of the app or of the group. The state of an
interaction is already a pure function of its events, so a mode in the start event means every
device enforces the same rules for that one interaction with nothing to negotiate — and a late
joiner reading the log reaches the same conclusion as everybody else. And it is *visible*: a
participant can see which mode is in force instead of trusting that the right one was used.

### The two modes

| `reveal` | Who can see an answer before the reveal | Status |
|---|---|---|
| `host` | the host only | **implemented first** |
| `commit` | nobody | specified, deferred |

**Named for who can see early, not for the reveal.** Both reveal once, at the end. A name like
`REVEAL_ONCE` describes what they have in common and so says nothing; six months on it would read
as though the other mode revealed repeatedly.

**`host`** is the host keeping each answer to itself until somebody calls the reveal, then sending
the set. It is the same shape as a group's read counts, which the host already tallies rather than
relays. It adds no trust: under F1 the host holds a separate session with each member and must
open and re-seal to relay at all, so **it already reads every message in the group** (D10). A
mechanism protecting estimates from a host that reads everything else would be spending complexity
in an odd place.

**`commit`** is commit–reveal: each phone first sends a hash of its value and a random salt, and
only once everybody has committed does it send the value and salt for the others to check. Nobody
sees a value early, the host included, and nobody can change theirs after seeing another. Deferred
because it is the larger half — hashing, salts, a two-phase state machine — and because of one
genuine open problem: **an estimation where somebody commits and then leaves can never complete.**
That needs an answer (a timeout? a quorum? the starter forcing a reveal and the missing value
counting as absent?) and the answer should be shaped by a real use rather than guessed at now.

`commit` needs its own capability, `interaction.estimate.commit`, not merely the mode string: a
build that does not understand it cannot take part safely. Under the existing rule — an unknown
event type or value is kept and ignored — such a build shows the estimation *not at all*, rather
than showing one whose rules it is not enforcing. That is the right failure, and it means a
commit-mode estimation is invisible to older members rather than degraded. Accepted deliberately.

### What is not on the wire: throttling

A host batching its fan-out — not sending an update for every single answer — is a **host
implementation detail and stays one.** Because state is a pure function of the events, batching
changes only *when* events arrive, never what any device computes, so the host may coalesce sends
without telling anyone and no device will disagree about the result. Putting it in the start event
would make an interaction's meaning depend on a performance setting, and would promise a delivery
timing that BLE does not give us to promise.

The scale that motivated it is also smaller than it looks: a BLE peripheral holds a handful of
links — around seven in practice on Android, with no higher ceiling to raise — and the largest
group ever run here is three phones. If this ever does bite, the fix belongs in the host's send
loop.

### Candidate kinds

`kind` is a free string and `event` is opaque JSON, so a new kind of interaction needs **no
protocol change at all** — only its own rules object and its own capability. That is what §7's
one-table design was for, and it is why the ideas below are recorded rather than built.

| Kind | Note |
|---|---|
| `estimate` | next. The first kind needing `reveal`; see above |
| `auction` | **not** a vote with different reveal timing (idea raised 2026-12-28). It has its own state function: a current high bid, an ordering over bids, an end condition, and usually *public* bids rather than hidden ones. Bending the vote machinery into it would misshape both. Its interesting question is what ends it, since there is no agreed clock — the same problem a vote avoided by having no closing time |
| `game.<name>` | §7's original third step, a turn-based game. Unexamined |
