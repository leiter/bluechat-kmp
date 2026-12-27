package com.bluechat.data.identity

import com.bluechat.data.protocol.Envelope
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The M3 handshake between two gates, one per end of a link, and what each lets through. */
class LinkGateTest {
    private val alice = KeyPairIdentity.generate()
    private val bob = KeyPairIdentity.generate()
    private val mallory = KeyPairIdentity.generate()

    /** A third member of a group Alice hosts: Bob never has a link to her. */
    private val carol = KeyPairIdentity.generate()

    /** Runs the whole handshake between two fresh gates; returns them. */
    private fun handshake(a: LinkGate = LinkGate(alice), b: LinkGate = LinkGate(bob)): Pair<LinkGate, LinkGate> {
        assertTrue(b.admit(a.hello()).answerWithProfile)
        assertTrue(a.admit(b.hello()).answerWithProfile)
        assertNotNull(b.admit(a.profile("Alice")).deliver)
        assertNotNull(a.admit(b.profile("Bob")).deliver)
        return a to b
    }

    private fun text(from: String, body: String = "hi") =
        Envelope.Text(senderId = from, messageId = "m", sentAt = 0L, body = body)

    /** A message in the group Alice hosts, as its author builds it. */
    private fun groupText(from: KeyPairIdentity, body: String = "hi") = AuthorSignature.sign(
        from,
        Envelope.Text(senderId = from.peerId, messageId = "m", sentAt = 0L, body = body, conversationId = GROUP),
    )

    @Test
    fun `two gates verify each other`() {
        val (a, b) = handshake()
        assertTrue(a.verified)
        assertTrue(b.verified)
        assertEquals(bob.peerId, a.peerId)
        assertEquals(alice.peerId, b.peerId)
    }

    @Test
    fun `after the handshake only the peer's own messages pass`() {
        val (a, b) = handshake()
        assertNotNull(b.admit(a.seal(text(alice.peerId))).deliver)
        assertNotNull(b.admit(a.seal(text(mallory.peerId))).refused)
    }

    @Test
    fun `nothing passes before the handshake`() {
        val b = LinkGate(bob)
        b.admit(LinkGate(alice).hello())
        assertNotNull(b.admit(text(alice.peerId)).refused)
        assertNull(b.peerId)
    }

    @Test
    fun `a profile signed for another link is refused`() {
        // Alice's profile, recorded on her link to Bob...
        val bobOnFirstLink = LinkGate(bob)
        val aliceGate = LinkGate(alice)
        aliceGate.admit(bobOnFirstLink.hello())
        val recorded = aliceGate.profile("Alice")
        assertTrue(bobOnFirstLink.admit(aliceGate.hello()).answerWithProfile)
        assertNotNull(bobOnFirstLink.admit(recorded).deliver)

        // ...replayed by Mallory on a new link, after a Hello in Alice's name.
        val bobOnSecondLink = LinkGate(bob)
        val forgedHello = Envelope.Hello(senderId = alice.peerId, nonce = aliceGate.hello().nonce)
        bobOnSecondLink.admit(forgedHello)
        val admission = bobOnSecondLink.admit(recorded)
        assertNull(admission.deliver)
        assertNotNull(admission.refused)
        assertFalse(bobOnSecondLink.verified)
    }

    @Test
    fun `a profile whose name was changed on the way is refused`() {
        val a = LinkGate(alice)
        val b = LinkGate(bob)
        a.admit(b.hello())
        b.admit(a.hello())
        val tampered = a.profile("Alice").copy(displayName = "Alice's bank")
        assertNotNull(b.admit(tampered).refused)
    }

    @Test
    fun `a profile signed by another key than its Hello claimed is refused`() {
        val b = LinkGate(bob)
        val m = LinkGate(mallory)
        m.admit(b.hello())
        b.admit(Envelope.Hello(senderId = alice.peerId, nonce = m.hello().nonce))
        val forged = m.profile("Alice").copy(senderId = alice.peerId)
        assertNotNull(b.admit(forged).refused)
    }

    @Test
    fun `an unsigned profile claiming a key is refused`() {
        val b = LinkGate(bob)
        assertNotNull(b.admit(Envelope.Profile(senderId = alice.peerId, displayName = "Alice")).refused)
        assertNull(b.peerId)
    }

    @Test
    fun `an unsigned profile after a Hello is a downgrade - and refused`() {
        val b = LinkGate(bob)
        b.admit(LinkGate(alice).hello())
        assertNotNull(b.admit(Envelope.Profile(senderId = OLD_ID, displayName = "Alice")).refused)
    }

    @Test
    fun `a build before M3 is let in unverified - under its own id only - and answered once`() {
        val b = LinkGate(bob)
        val first = b.admit(Envelope.Profile(senderId = OLD_ID, displayName = "Old"))
        assertNotNull(first.deliver)
        assertTrue(first.answerWithProfile)
        assertFalse(b.verified)
        assertEquals(OLD_ID, b.peerId)

        assertNull(b.profile("Bob").signature, "nothing to sign: the old build sent no nonce")
        assertFalse(b.admit(Envelope.Profile(senderId = OLD_ID, displayName = "Old, renamed")).answerWithProfile)
        assertNotNull(b.admit(text(OLD_ID)).deliver)
        assertNotNull(b.admit(text(alice.peerId)).refused)
    }

    @Test
    fun `a Hello whose id is not a key - or whose nonce is malformed - is refused`() {
        val b = LinkGate(bob)
        assertNotNull(b.admit(Envelope.Hello(senderId = OLD_ID, nonce = "AAAAAAAAAAAAAAAAAAAAAA")).refused)
        assertNotNull(b.admit(Envelope.Hello(senderId = alice.peerId, nonce = "not base64 !")).refused)
        assertNotNull(b.admit(Envelope.Hello(senderId = alice.peerId, nonce = "AAAA")).refused)
    }

    private companion object {
        const val OLD_ID = "6f1c2d3e-0000-4000-8000-000000000001"
        const val GROUP = "group-1"
    }

    // ---- M4 (D10): a group message is relayed by the host, and signed by its author ----

    @Test
    fun `a group message signed by its author passes through the host - M4`() {
        // Bob has no link to Carol and has never met her. Her id is her public key, so he can
        // still check that Alice relayed what Carol wrote.
        val (host, bobsEnd) = handshake()
        val relayed = host.seal(groupText(carol, "from Carol"))

        val delivered = bobsEnd.admit(relayed).deliver
        assertEquals(carol.peerId, assertNotNull(delivered).senderId)
    }

    @Test
    fun `a group message the host rewrote is refused`() {
        val (host, bobsEnd) = handshake()
        // Alice relays Carol's message with the body changed. This is the whole point of D10.
        val tampered = (groupText(carol, "from Carol") as Envelope.Text).copy(body = "I quit")

        assertNotNull(bobsEnd.admit(host.seal(tampered)).refused)
    }

    @Test
    fun `a group message the host invented is refused`() {
        val (host, bobsEnd) = handshake()
        val forged = Envelope.Text(
            senderId = carol.peerId, messageId = "m", sentAt = 0L, body = "I quit", conversationId = GROUP,
        )

        assertNotNull(bobsEnd.admit(host.seal(forged)).refused)
    }

    @Test
    fun `a group message signed by the wrong key is refused`() {
        val (host, bobsEnd) = handshake()
        // Carol's name over Mallory's signature.
        val signed = groupText(mallory).copy(senderId = carol.peerId)

        assertNotNull(bobsEnd.admit(host.seal(signed)).refused)
    }

    @Test
    fun `a signed message naming no conversation is refused`() {
        // A relayed message always belongs to a conversation. Without one this would be a host
        // putting a message into the direct chat with somebody it is only relaying for.
        val (host, bobsEnd) = handshake()
        val signed = AuthorSignature.sign(carol, text(carol.peerId))

        assertNotNull(bobsEnd.admit(host.seal(signed)).refused)
    }

    @Test
    fun `a direct message still carries no signature`() {
        // The field is left out of the JSON entirely, so a direct message stays byte-for-byte
        // what a build before M4 sends.
        assertNull(text(alice.peerId).authorSignature)
    }
}
