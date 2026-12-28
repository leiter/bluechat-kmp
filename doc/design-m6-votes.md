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
