package com.bluechat.data.identity

import com.bluechat.data.protocol.Envelope
import com.bluechat.domain.model.PeerProtocol
import kotlin.io.encoding.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** F1 (`doc/design-f1-encryption.md`): the key exchange inside the handshake, and sealed links. */
class LinkGateSealingTest {
    private val alice = KeyPairIdentity.generate()
    private val bob = KeyPairIdentity.generate()
    private val mallory = KeyPairIdentity.generate()

    /** The handshake, with [relay] free to change each Hello on its way. Profiles as they are. */
    private fun handshake(
        a: LinkGate = LinkGate(alice),
        b: LinkGate = LinkGate(bob),
        relay: (Envelope.Hello) -> Envelope.Hello = { it },
    ): Pair<LinkGate.Admission, LinkGate.Admission> {
        b.admit(relay(a.hello()))
        a.admit(relay(b.hello()))
        return b.admit(a.profile("Alice")) to a.admit(b.profile("Bob"))
    }

    private fun text(from: String, body: String = "hi") =
        Envelope.Text(senderId = from, messageId = "m-$body", sentAt = 0L, body = body)

    private fun sealedPair(): Pair<LinkGate, LinkGate> {
        val a = LinkGate(alice)
        val b = LinkGate(bob)
        val (atB, atA) = handshake(a, b)
        assertNotNull(atB.deliver)
        assertNotNull(atA.deliver)
        return a to b
    }

    @Test
    fun `two F1 builds seal the link - and what goes out is unreadable`() {
        val (a, b) = sealedPair()
        assertTrue(a.sealed && b.sealed)
        assertTrue(PeerProtocol.SEALED in a.profile("Alice").capabilities)

        val wire = assertIs<Envelope.Sealed>(a.seal(text(alice.peerId, "meet at the bridge")))
        assertFalse("bridge" in wire.box)
        assertEquals("meet at the bridge", assertIs<Envelope.Text>(b.admit(wire).deliver).body)

        // And the other way, under the other key.
        val back = assertIs<Envelope.Sealed>(b.seal(Envelope.Typing(senderId = bob.peerId, isTyping = true)))
        assertIs<Envelope.Typing>(a.admit(back).deliver)
    }

    @Test
    fun `the handshake itself is never sealed`() {
        val (a, _) = sealedPair()
        assertIs<Envelope.Hello>(a.seal(a.hello()))
        assertIs<Envelope.Profile>(a.seal(a.profile("Alice")))
    }

    @Test
    fun `plaintext on a sealed link is refused - as someone injecting`() {
        val (_, b) = sealedPair()
        val admission = b.admit(text(alice.peerId))
        assertNull(admission.deliver)
        assertTrue(admission.identityFailure)
    }

    @Test
    fun `a tampered box - a replayed one and a too old one are refused`() {
        val (a, b) = sealedPair()
        val first = a.seal(text(alice.peerId, "one")) as Envelope.Sealed
        val box = base64.decode(first.box).also { it[it.size - 1] = (it[it.size - 1].toInt() xor 1).toByte() }
        assertNotNull(b.admit(first.copy(box = base64.encode(box))).refused, "tampered")
        assertNotNull(b.admit(first.copy(seq = first.seq + 1)).refused, "moved to another counter")

        assertNotNull(b.admit(first).deliver)
        assertNotNull(b.admit(first).refused, "replayed")

        repeat(ReplayWindow.SIZE) { assertNotNull(b.admit(a.seal(text(alice.peerId, "n$it"))).deliver) }
        val late = a.seal(text(alice.peerId, "late")) as Envelope.Sealed
        assertNotNull(b.admit(late.copy(seq = 0)).refused, "older than the window")
    }

    @Test
    fun `a replayed profile cannot reset the replay window`() {
        val a = LinkGate(alice)
        val b = LinkGate(bob)
        b.admit(a.hello())
        a.admit(b.hello())
        val aliceProfile = a.profile("Alice")
        assertNotNull(b.admit(aliceProfile).deliver)
        assertNotNull(a.admit(b.profile("Bob")).deliver)

        val recorded = a.seal(text(alice.peerId, "pay 10"))
        assertNotNull(b.admit(recorded).deliver)

        // A relay plays the profile again (its signature still verifies), then the old message.
        assertTrue(b.admit(aliceProfile).identityFailure, "a second profile on one link")
        assertNotNull(b.admit(recorded).refused, "replayed after the profile")
    }

    @Test
    fun `two messages that arrive in the other order both get through - once`() {
        val (a, b) = sealedPair()
        val one = a.seal(text(alice.peerId, "one"))
        val two = a.seal(text(alice.peerId, "two"))
        assertNotNull(b.admit(two).deliver)
        assertNotNull(b.admit(one).deliver)
        assertNotNull(b.admit(one).refused)
    }

    @Test
    fun `a sealed message naming someone else is refused`() {
        val (a, b) = sealedPair()
        assertNotNull(b.admit(a.seal(text(mallory.peerId))).refused)
    }

    @Test
    fun `an M3 build gets in verified but unsealed - both ways`() {
        val m3 = LinkGate(alice, sealing = false)
        val f1 = LinkGate(bob)
        assertNull(m3.hello().ephemeralKey)
        val (atF1, atM3) = handshake(m3, f1)
        assertNotNull(atF1.deliver)
        assertNotNull(atM3.deliver)
        assertTrue(f1.verified && m3.verified)
        assertFalse(f1.sealed || m3.sealed)

        // Plaintext both ways, as before F1.
        assertIs<Envelope.Text>(f1.seal(text(bob.peerId)))
        assertNotNull(f1.admit(m3.seal(text(alice.peerId))).deliver)
    }

    @Test
    fun `a relay stripping one key breaks the signatures`() {
        var first = true
        val (atB, atA) = handshake(relay = { hello -> if (first) { first = false; hello.copy(ephemeralKey = null) } else hello })
        // Bob saw no key from Alice and checks a v1 transcript; Alice signed v2.
        assertTrue(atB.identityFailure)
        // Alice saw both keys, but Bob signed v1.
        assertTrue(atA.identityFailure)
    }

    @Test
    fun `a relay stripping both keys is caught as a downgrade`() {
        val a = LinkGate(alice)
        val b = LinkGate(bob)
        val (atB, atA) = handshake(a, b, relay = { it.copy(ephemeralKey = null) })
        // The v1 signatures verify, but both profiles announce sealing: refused.
        assertTrue(atB.identityFailure)
        assertTrue(atA.identityFailure)
        assertNull(a.peerId)
        assertNull(b.peerId)
    }

    @Test
    fun `a relay swapping in its own key breaks the signatures`() {
        val own = base64.encode(SessionCrypto.newEphemeralKey().publicKey)
        val (atB, atA) = handshake(relay = { it.copy(ephemeralKey = own) })
        assertTrue(atB.identityFailure)
        assertTrue(atA.identityFailure)
    }

    @Test
    fun `a malformed key is refused`() {
        // An all-zero (low-order) key is refused by SessionCrypto.agree: SessionCryptoVectorsTest.
        val b = LinkGate(bob)
        assertTrue(b.admit(LinkGate(alice).hello().copy(ephemeralKey = "AAAA")).identityFailure)
    }

    @Test
    fun `a link carried over a relaunch keeps its keys - and counts above the old process`() {
        val (a, b) = sealedPair()
        assertNotNull(b.admit(a.seal(text(alice.peerId, "before"))).deliver)
        val beforeRelaunch = b.seal(text(bob.peerId, "from the old process")) as Envelope.Sealed

        val remembered = assertNotNull(b.exportSession())
        val resumed = LinkGate(bob).apply { resume(alice.peerId, verified = true, session = remembered) }
        assertTrue(resumed.sealed)

        assertEquals("woke you up", (resumed.admit(a.seal(text(alice.peerId, "woke you up"))).deliver as Envelope.Text).body)
        val after = resumed.seal(text(bob.peerId, "back")) as Envelope.Sealed
        assertTrue(after.seq > beforeRelaunch.seq)
        assertNotNull(a.admit(beforeRelaunch).deliver)
        assertEquals("back", (a.admit(after).deliver as Envelope.Text).body)
        assertEquals(remembered.epoch + 1, resumed.exportSession()?.epoch)
    }

    @Test
    fun `remembered keys that cannot be read are not resumed - unsealed or otherwise`() {
        val gate = LinkGate(bob)
        val broken = com.bluechat.data.ble.RememberedSession(sendKey = "short", receiveKey = "short", epoch = 0)
        assertFalse(gate.resume(alice.peerId, verified = true, session = broken))
        assertNull(gate.peerId)
        assertFalse(gate.sealed)
    }

    private val base64 = Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT)
}
