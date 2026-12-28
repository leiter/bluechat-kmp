package com.bluechat.domain.group

import com.bluechat.domain.model.ConversationInfo
import com.bluechat.domain.model.ConversationKind
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** One test per rule in [GroupDeparture] (M6). */
class GroupDepartureTest {

    private val us = "us"
    private val host = "host"
    private val alice = "alice"
    private val bob = "bob"

    private fun groupWeHost(members: List<String> = listOf(alice, bob)) =
        ConversationInfo("g", ConversationKind.Group, "Group", ownerId = us, members = members)

    private fun groupHostedByHost(members: List<String> = listOf(host, alice)) =
        ConversationInfo("g", ConversationKind.Group, "Group", ownerId = host, members = members)

    private fun verdict(
        info: ConversationInfo?,
        fromPeer: String,
        memberId: String,
    ) = GroupDeparture.verdict(info, fromPeer, memberId, us)

    private fun assertRefused(v: GroupDeparture.Verdict, hint: String) {
        assertTrue(v is GroupDeparture.Verdict.Refuse, "expected a refusal for $hint, got $v")
    }

    @Test
    fun `a member of a group we host may leave it - M6`() {
        assertEquals(
            GroupDeparture.Verdict.Remove(alice),
            verdict(groupWeHost(), fromPeer = alice, memberId = alice),
        )
    }

    @Test
    fun `our host may tell us that another member left - M6`() {
        assertEquals(
            GroupDeparture.Verdict.Remove(alice),
            verdict(groupHostedByHost(), fromPeer = host, memberId = alice),
        )
    }

    @Test
    fun `one member cannot evict another from a group we host - M6`() {
        // The rule that matters most: as the host we hear from each member directly, so a
        // departure naming somebody else is one member throwing another out.
        assertRefused(
            verdict(groupWeHost(), fromPeer = bob, memberId = alice),
            "bob evicting alice",
        )
    }

    @Test
    fun `a member who is not the host cannot announce a departure - M6`() {
        assertRefused(
            verdict(groupHostedByHost(members = listOf(host, alice, bob)), fromPeer = bob, memberId = alice),
            "bob speaking for the host",
        )
    }

    @Test
    fun `nobody can tell us that we left - M6`() {
        // Our own departure is `leftAt`, which this phone decides. A host able to clear it could
        // quietly put us back in a group we had walked out of.
        //
        // **This test does not prove that rule.** Deleting the `memberId == localPeerId` guard
        // leaves it green, because we are never listed in `members` (`ConversationInfo`, and
        // `rememberGroup` filters us out), so the membership check refuses it anyway. The guard
        // is a backstop for that invariant breaking somewhere else, and it cannot be exercised
        // from here without asserting a state the rest of the app does not produce. Kept, and
        // said plainly, rather than left looking like cover it is not.
        assertRefused(
            verdict(groupHostedByHost(), fromPeer = host, memberId = us),
            "the host saying we left",
        )
    }

    @Test
    fun `a departure from a topic is refused - M6`() {
        assertRefused(
            verdict(
                ConversationInfo("t", ConversationKind.Topic, "Topic", ownerId = us, members = listOf(alice)),
                fromPeer = alice,
                memberId = alice,
            ),
            "leaving a topic",
        )
    }

    @Test
    fun `a departure from a conversation we do not know is refused - M6`() {
        assertRefused(verdict(null, fromPeer = alice, memberId = alice), "an unknown conversation")
    }

    @Test
    fun `leaving twice changes nothing the second time - M6`() {
        // Checked against the membership, so a repeat is refused rather than applied twice.
        assertRefused(
            verdict(groupWeHost(members = listOf(bob)), fromPeer = alice, memberId = alice),
            "alice leaving when she is already out",
        )
    }

    @Test
    fun `the host leaving its own group is not a departure we can apply - M6`() {
        // The host *is* in `members` on a member's copy, so without an explicit rule this
        // would pass and remove the one peer the group is reached through -- after which the
        // host's own messages are refused as coming from an outsider. What should happen to a
        // group whose host walks out is an open question; refusing is the only answer that does
        // not half-apply it.
        assertRefused(
            verdict(groupHostedByHost(members = listOf(host, alice)), fromPeer = host, memberId = host),
            "the host leaving",
        )
    }
}
