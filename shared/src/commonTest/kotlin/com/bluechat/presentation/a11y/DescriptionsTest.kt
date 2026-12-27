package com.bluechat.presentation.a11y

import com.bluechat.domain.model.ChatMessage
import com.bluechat.domain.model.DeliveryStatus
import kotlin.test.Test
import kotlin.test.assertEquals

class DescriptionsTest {

    private fun message(text: String, mine: Boolean, status: DeliveryStatus = DeliveryStatus.Sent) =
        ChatMessage(conversationId = "d", message = text, isFromLocalUser = mine, deliveryStatus = status)

    @Test
    fun ownMessageSaysWhoWhenWhatAndHowFarItGot() {
        assertEquals(
            "You, 10:42: Hello. Read.",
            describeMessage(message("Hello", mine = true, DeliveryStatus.Read), "Ada", "10:42"),
        )
    }

    @Test
    fun ownGroupMessageSaysTheReadCountRatherThanTheStatus() {
        // The bubble shows the count in place of the tick, so the spoken version must match.
        // It said "Sent" while the screen said "Read by 1 of 2" (found on a device).
        assertEquals(
            "You, 10:42: Hello. Read by 1 of 2.",
            describeMessage(
                message("Hello", mine = true).copy(groupReaders = 1, groupMembers = 2),
                "Ada",
                "10:42",
            ),
        )
    }

    @Test
    fun aDirectMessageStillSaysItsDeliveryStatus() {
        assertEquals(
            "You, 10:42: Hello. Sent.",
            describeMessage(message("Hello", mine = true), "Ada", "10:42"),
        )
    }

    @Test
    fun theirMessageIsAttributedToThemAndHasNoDeliveryState() {
        assertEquals("Ada, 10:42: Hi", describeMessage(message("Hi", mine = false), "Ada", "10:42"))
    }

    @Test
    fun withoutNameOrTimeItStillReadsAsASentence() {
        assertEquals("Them: Hi", describeMessage(message("Hi", mine = false), null, ""))
        assertEquals("Them: Hi", describeMessage(message("Hi", mine = false), "  ", ""))
    }

    @Test
    fun aFailedOrQueuedMessageSaysSo() {
        assertEquals("You: x. Failed.", describeMessage(message("x", mine = true, DeliveryStatus.Failed), null, ""))
        assertEquals("You: x. Queued.", describeMessage(message("x", mine = true, DeliveryStatus.Queued), null, ""))
    }

    @Test
    fun unreadCountIsAPhraseNotABareNumber() {
        assertEquals("1 unread message", unreadLabel(1))
        assertEquals("120 unread messages", unreadLabel(120))
    }
}
