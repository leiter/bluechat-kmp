package com.bluechat.domain.interaction

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive

/** A yes/no answer. Anything else on the wire is kept and not counted. */
enum class Choice { Yes, No }

/**
 * What a yes/no vote looks like now (M6 step 1, `doc/design-m6-votes.md`).
 *
 * Derived from its events and nothing else, the way the chat list is derived from messages
 * (C1): every device holds the same events and so shows the same state, and none of this needs
 * a radio to test.
 */
data class VoteState(
    val interactionId: String,
    /**
     * Null until the `start` arrives, which may be *after* an answer: a relayed event takes a
     * different path from a direct one, and a member catching up is handed a backlog. A vote
     * with no question yet is not shown, but its answers are already counted.
     */
    val question: String? = null,
    /** Who asked. Only their `close` counts. */
    val startedBy: String? = null,
    /** Each voter's last answer. One entry per voter, however many times they changed it. */
    val answers: Map<String, Choice> = emptyMap(),
    /** The author's clock on the accepted `close`, or null while the vote is open. */
    val closedAt: Long? = null,
) {
    val isStarted: Boolean get() = question != null
    val isClosed: Boolean get() = closedAt != null
    val yes: Int get() = answers.count { it.value == Choice.Yes }
    val no: Int get() = answers.count { it.value == Choice.No }

    /** How many people have answered. The denominator is the conversation's membership. */
    val voted: Int get() = answers.size

    /** What [voter] last said, or null if they have not answered. */
    fun choiceOf(voter: String): Choice? = answers[voter]
}

/** The pure rules. See `doc/design-m6-votes.md`; each bullet there is a test. */
object Votes {

    const val KIND = "vote"

    /**
     * The state of one vote, from whatever events have arrived.
     *
     * Events for other interactions are ignored, so a conversation's whole event list can be
     * handed in. Nothing here rejects an event for *who sent it*: that question is settled
     * before storage, by the coordinator, which files an event only from a member of the
     * conversation. A rule enforced at the door is not a rule the reducer can get wrong.
     */
    fun stateOf(interactionId: String, events: List<InteractionEvent>): VoteState {
        val mine = events.filter { it.interactionId == interactionId && it.kind == KIND }
            .sortedWith(InteractionEvent.ORDER)

        // The first start wins, and whoever sent it is the starter. Two starts for one id
        // means a collision or mischief; picking the earliest by the same rule everywhere
        // means two devices still agree, which matters more than which one is "right".
        val start = mine.filter { it.type() == "start" }.minWithOrNull(InteractionEvent.ORDER)
        val startedBy = start?.senderId

        // Only the starter closes it, and the first close they send is the one that counts:
        // a vote does not reopen.
        val closedAt = mine
            .filter { it.type() == "close" && it.senderId == startedBy }
            .minWithOrNull(InteractionEvent.ORDER)
            ?.sentAt

        val answers = mine.asSequence()
            .filter { it.type() == "answer" }
            // An answer after the close is ignored. At exactly the close it still counts:
            // the two clocks are the same author's only when one person did both.
            .filter { closedAt == null || it.sentAt <= closedAt }
            .mapNotNull { event -> event.choice()?.let { event to it } }
            .groupBy { (event, _) -> event.senderId }
            // The last answer wins: changing your mind is ordinary in a chat.
            .mapValues { (_, theirs) -> theirs.maxWith(compareBy(InteractionEvent.ORDER) { it.first }).second }

        return VoteState(
            interactionId = interactionId,
            question = start?.event?.string("question"),
            startedBy = startedBy,
            answers = answers,
            closedAt = closedAt,
        )
    }

    /** Every vote in [events], newest first by when it was started. */
    fun allIn(events: List<InteractionEvent>): List<VoteState> = events
        .filter { it.kind == KIND }
        .map { it.interactionId }
        .distinct()
        .map { stateOf(it, events) }
        .sortedByDescending { state ->
            events.filter { it.interactionId == state.interactionId && it.type() == "start" }
                .minOfOrNull { it.sentAt } ?: Long.MAX_VALUE
        }

    /** The event bodies, so one place builds what another reads. */
    fun start(question: String): JsonObject = JsonObject(
        mapOf("type" to JsonPrimitive("start"), "question" to JsonPrimitive(question))
    )

    fun answer(choice: Choice): JsonObject = JsonObject(
        mapOf(
            "type" to JsonPrimitive("answer"),
            "choice" to JsonPrimitive(if (choice == Choice.Yes) "yes" else "no"),
        )
    )

    fun close(): JsonObject = JsonObject(mapOf("type" to JsonPrimitive("close")))

    /**
     * An event's type, or null when it has none. An unknown type is kept and ignored rather
     * than refused, so a later kind of event does not make an older build unable to read the
     * vote at all.
     */
    private fun InteractionEvent.type(): String? = event.string("type")

    private fun InteractionEvent.choice(): Choice? = when (event.string("choice")) {
        "yes" -> Choice.Yes
        "no" -> Choice.No
        // Not a choice this build knows. Kept in the table, left out of the tally: counting it
        // as a No would put words in somebody's mouth.
        else -> null
    }

    private fun JsonObject.string(key: String): String? =
        runCatching { this[key]?.jsonPrimitive?.content }.getOrNull()
}
