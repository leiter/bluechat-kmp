package com.bluechat.presentation

import com.bluechat.data.identity.KeyPairIdentity
import com.bluechat.data.identity.PeerIds
import com.bluechat.demo.DemoModeSettings
import com.bluechat.domain.model.Contact
import com.bluechat.domain.model.PeerProtocol
import com.bluechat.presentation.a11y.peerIdentityLabel
import com.bluechat.presentation.chat.FakePeerDirectory
import com.bluechat.presentation.chat.PeerIdentity
import com.bluechat.presentation.chat.observePeerIdentity
import com.bluechat.presentation.contacts.ContactsUiState
import com.bluechat.presentation.settings.SettingsViewModel
import com.bluechat.testing.InMemoryAppPreferences
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** The small M3 additions: own key in Settings, the chat's verified mark, the namesake hint. */
class IdentityPresentationTest {

    private fun contact(id: String, name: String?, firstSeenAt: Long, nickname: String? = null) = Contact(
        contactId = id,
        announcedName = name,
        nickname = nickname,
        lastTransportId = "addr-$id",
        firstSeenAt = firstSeenAt,
        lastSeenAt = firstSeenAt,
        fingerprint = PeerIds.fingerprint(id),
    )

    // --- The chat's top bar -------------------------------------------------------------------

    @Test
    fun `a peer whose id is a key reads as verified`() = runTest {
        val key = KeyPairIdentity.generate().peerId
        assertEquals(PeerIdentity.Verified, FakePeerDirectory(key).observePeerIdentity("addr").first())
    }

    @Test
    fun `a verified peer whose build seals reads as encrypted - an M3 one as not encrypted`() = runTest {
        val key = KeyPairIdentity.generate().peerId
        val f1 = contact(key, "Anna", 1L).copy(protocol = PeerProtocol.LOCAL)
        assertEquals(PeerIdentity.Encrypted, FakePeerDirectory(key, f1).observePeerIdentity("addr").first())

        val m3 = contact(key, "Anna", 1L).copy(protocol = PeerProtocol(version = 1, capabilities = emptySet()))
        assertEquals(PeerIdentity.Verified, FakePeerDirectory(key, m3).observePeerIdentity("addr").first())
        assertEquals("Verified, not encrypted", peerIdentityLabel(PeerIdentity.Verified))
    }

    @Test
    fun `a known peer on a build before M3 reads as unverified`() = runTest {
        val old = "6f1c2d3e-0000-4000-8000-000000000001"
        val directory = FakePeerDirectory(old, contact(old, "Anna", 1L))
        assertEquals(PeerIdentity.Unverified, directory.observePeerIdentity("addr").first())
    }

    @Test
    fun `a chat with nobody announced yet says nothing either way`() = runTest {
        assertNull(FakePeerDirectory("AA:BB:CC:DD:EE:01").observePeerIdentity("AA:BB:CC:DD:EE:01").first())
    }

    // --- The namesake hint --------------------------------------------------------------------

    @Test
    fun `a newer contact with a known name is told about the older one - not the other way round`() {
        val known = contact(KeyPairIdentity.generate().peerId, "Anna", firstSeenAt = 1L)
        val newcomer = contact(KeyPairIdentity.generate().peerId, "anna ", firstSeenAt = 2L)
        val state = ContactsUiState(contacts = listOf(newcomer, known))

        assertEquals("Anna", state.olderNamesakeOf(newcomer))
        assertNull(state.olderNamesakeOf(known))
    }

    @Test
    fun `renaming either one ends the hint`() {
        val known = contact(KeyPairIdentity.generate().peerId, "Anna", firstSeenAt = 1L, nickname = "Anna (old phone)")
        val newcomer = contact(KeyPairIdentity.generate().peerId, "Anna", firstSeenAt = 2L)
        assertNull(ContactsUiState(contacts = listOf(known, newcomer)).olderNamesakeOf(newcomer))
    }

    @Test
    fun `contacts without a name are never namesakes`() {
        val a = contact(KeyPairIdentity.generate().peerId, null, firstSeenAt = 1L)
        val b = contact(KeyPairIdentity.generate().peerId, null, firstSeenAt = 2L)
        assertNull(ContactsUiState(contacts = listOf(a, b)).olderNamesakeOf(b))
    }

    // --- Settings -------------------------------------------------------------------------------

    @Test
    fun `settings show this install's own fingerprint`() {
        val identity = KeyPairIdentity.generate()
        val demoMode = object : DemoModeSettings {
            override val isAvailable = false
            override val isEnabled = false
            override val isActive = false
            override fun setEnabled(enabled: Boolean) = Unit
        }
        val viewModel = SettingsViewModel(InMemoryAppPreferences(displayName = "Me"), demoMode, identity)
        assertEquals(identity.fingerprint, viewModel.state.value.ownFingerprint)
    }
}
