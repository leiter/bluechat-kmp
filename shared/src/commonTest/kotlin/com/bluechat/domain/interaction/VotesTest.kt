package com.bluechat.domain.interaction

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The rules of a yes/no vote (M6 step 1), with no storage and no radio: state is a pure
 * function of the events, so this is the whole of what a vote *means*.
 *
 * Each test is a bullet in `doc/design-m6-votes.md`.
 */
class VotesTest {

    @Test
    fun `a vote with no events at all is not started`() {
        val state = Votes.stateOf(VOTE, emptyList())

        assertFalse(state.isStarted)
        assertFalse(state.isClosed)
        assertEquals(0, state.voted)
    }

    @Test
    fun `the question and the answers are counted`() {
        val state = Votes.stateOf(
            VOTE,
            listOf(
                started("anna", "Pizza tonight?", at = 1),
                answered("anna", Choice.Yes, at = 2),
                answered("bob", Choice.Yes, at = 3),
                answered("cara", Choice.No, at = 4),
            ),
        )

        assertEquals("Pizza tonight?", state.question)
        assertEquals("anna", state.startedBy)
        assertEquals(2, state.yes)
        assertEquals(1, state.no)
        assertEquals(3, state.voted)
    }

    @Test
    fun `an answer that arrives before the start is still counted`() {
        // A relayed event takes a different path from a direct one, and a member catching up is
        // handed a backlog. Order of arrival is not order of sending, and neither is the truth.
        val state = Votes.stateOf(
            VOTE,
            listOf(
                answered("bob", Choice.Yes, at = 2),
                started("anna", "Pizza tonight?", at = 1),
            ),
        )

        assertEquals("Pizza tonight?", state.question)
        assertEquals(1, state.yes)
    }

    @Test
    fun `answers to a vote whose question has not arrived are kept`() {
        // Not shown -- there is nothing to show -- but not thrown away either, or the question
        // arriving later would show a vote nobody had answered.
        val state = Votes.stateOf(VOTE, listOf(answered("bob", Choice.Yes, at = 2)))

        assertFalse(state.isStarted)
        assertNull(state.question)
        assertEquals(1, state.yes)
    }

    @Test
    fun `the last answer from one voter is the one that counts`() {
        // Changing your mind is ordinary in a chat.
        val state = Votes.stateOf(
            VOTE,
            listOf(
                started("anna", "Pizza?", at = 1),
                answered("bob", Choice.Yes, at = 2),
                answered("bob", Choice.No, at = 3),
            ),
        )

        assertEquals(0, state.yes)
        assertEquals(1, state.no)
        assertEquals(1, state.voted, "one voter, not two answers")
        assertEquals(Choice.No, state.choiceOf("bob"))
    }

    @Test
    fun `two answers in the same millisecond settle the same way everywhere`() {
        // The id breaks the tie, so two phones holding the same events agree. Which one wins
        // matters far less than that they agree.
        val events = listOf(
            started("anna", "Pizza?", at = 1),
            answered("bob", Choice.Yes, at = 5, id = "aaa"),
            answered("bob", Choice.No, at = 5, id = "zzz"),
        )

        assertEquals(Choice.No, Votes.stateOf(VOTE, events).choiceOf("bob"))
        assertEquals(Choice.No, Votes.stateOf(VOTE, events.reversed()).choiceOf("bob"))
    }

    @Test
    fun `the starter may close it`() {
        val state = Votes.stateOf(
            VOTE,
            listOf(
                started("anna", "Pizza?", at = 1),
                answered("bob", Choice.Yes, at = 2),
                closed("anna", at = 3),
            ),
        )

        assertTrue(state.isClosed)
        assertEquals(1, state.yes, "what was already said still stands")
    }

    @Test
    fun `nobody else may close it`() {
        // A vote is one person's question. Anyone may answer; only the asker may stop asking.
        val state = Votes.stateOf(
            VOTE,
            listOf(
                started("anna", "Pizza?", at = 1),
                closed("bob", at = 2),
            ),
        )

        assertFalse(state.isClosed)
    }

    @Test
    fun `an answer after the close is ignored`() {
        val state = Votes.stateOf(
            VOTE,
            listOf(
                started("anna", "Pizza?", at = 1),
                closed("anna", at = 2),
                answered("bob", Choice.Yes, at = 3),
            ),
        )

        assertEquals(0, state.voted)
    }

    @Test
    fun `a vote does not reopen`() {
        // The first close counts, so a second one -- or one that arrives out of order -- cannot
        // move the line that answers are measured against.
        val state = Votes.stateOf(
            VOTE,
            listOf(
                started("anna", "Pizza?", at = 1),
                closed("anna", at = 5),
                closed("anna", at = 2),
                answered("bob", Choice.Yes, at = 3),
            ),
        )

        assertEquals(2L, state.closedAt)
        assertEquals(0, state.voted, "measured against the first close, not the last")
    }

    @Test
    fun `an event type this build does not know is ignored and breaks nothing`() {
        // What keeps a later kind of event from making this vote unreadable.
        val state = Votes.stateOf(
            VOTE,
            listOf(
                started("anna", "Pizza?", at = 1),
                answered("bob", Choice.Yes, at = 2),
                event("cara", at = 3, body = JsonObject(mapOf("type" to JsonPrimitive("shrug")))),
            ),
        )

        assertEquals("Pizza?", state.question)
        assertEquals(1, state.yes)
    }

    @Test
    fun `a choice this build does not know is not counted as either`() {
        // Counting an unknown answer as No would put words in somebody's mouth.
        val state = Votes.stateOf(
            VOTE,
            listOf(
                started("anna", "Pizza?", at = 1),
                event(
                    "bob",
                    at = 2,
                    body = JsonObject(
                        mapOf("type" to JsonPrimitive("answer"), "choice" to JsonPrimitive("maybe"))
                    ),
                ),
            ),
        )

        assertEquals(0, state.yes)
        assertEquals(0, state.no)
        assertEquals(0, state.voted)
    }

    @Test
    fun `an event with no type at all is ignored`() {
        val state = Votes.stateOf(
            VOTE,
            listOf(started("anna", "Pizza?", at = 1), event("bob", at = 2, body = JsonObject(emptyMap()))),
        )

        assertEquals("Pizza?", state.question)
        assertEquals(0, state.voted)
    }

    @Test
    fun `another interaction's events are not mixed in`() {
        // One table holds every interaction, so a conversation's whole list is handed in.
        val state = Votes.stateOf(
            VOTE,
            listOf(
                started("anna", "Pizza?", at = 1),
                answered("bob", Choice.Yes, at = 2),
                answered("cara", Choice.No, at = 3, interaction = "other-vote"),
            ),
        )

        assertEquals(1, state.voted)
    }

    @Test
    fun `an event of another kind is not read as a vote`() {
        // "estimate" and "game.x" will share the table. A vote reads only its own kind.
        val state = Votes.stateOf(
            VOTE,
            listOf(
                started("anna", "Pizza?", at = 1),
                answered("bob", Choice.Yes, at = 2).copy(kind = "estimate"),
            ),
        )

        assertEquals(0, state.voted)
    }

    @Test
    fun `the first start wins when two claim the same id`() {
        // A collision, or mischief. Either way two devices must agree, so the rule is the same
        // ordering used everywhere else rather than whichever arrived first.
        val events = listOf(
            started("anna", "Pizza?", at = 1),
            started("bob", "Curry?", at = 2),
        )

        assertEquals("Pizza?", Votes.stateOf(VOTE, events).question)
        assertEquals("anna", Votes.stateOf(VOTE, events.reversed()).startedBy)
    }

    @Test
    fun `every vote in a conversation is listed newest first`() {
        val state = Votes.allIn(
            listOf(
                started("anna", "Older?", at = 10),
                started("bob", "Newer?", at = 20, interaction = "vote-2"),
            )
        )

        assertEquals(listOf("Newer?", "Older?"), state.map { it.question })
    }

    private fun started(who: String, question: String, at: Long, interaction: String = VOTE) =
        event(who, at, Votes.start(question), interaction)

    private fun answered(
        who: String,
        choice: Choice,
        at: Long,
        id: String = "$who-$at",
        interaction: String = VOTE,
    ) = event(who, at, Votes.answer(choice), interaction, id)

    private fun closed(who: String, at: Long, interaction: String = VOTE) =
        event(who, at, Votes.close(), interaction)

    private fun event(
        who: String,
        at: Long,
        body: JsonObject,
        interaction: String = VOTE,
        id: String = "$who-$at",
    ) = InteractionEvent(
        interactionId = interaction,
        kind = Votes.KIND,
        senderId = who,
        messageId = id,
        sentAt = at,
        event = body,
    )

    private companion object {
        const val VOTE = "vote-1"
    }
}
