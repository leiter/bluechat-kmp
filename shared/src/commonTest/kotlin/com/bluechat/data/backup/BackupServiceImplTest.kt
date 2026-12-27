package com.bluechat.data.backup

import com.bluechat.domain.backup.BundleKind
import com.bluechat.domain.backup.ImportRefusal
import com.bluechat.domain.backup.ImportResult
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class BackupServiceImplTest {

    private val key = ByteArray(32) { it.toByte() }

    private suspend fun phone(withHistory: Boolean = false, identity: ByteArray? = key): Phone =
        Phone(identity).also { if (withHistory) it.seedHistory() }

    @Test
    fun `a full bundle carries the history to an empty phone`() = runTest {
        val old = phone(withHistory = true)
        val bytes = old.service.export(BundleKind.Full, PASSPHRASE)
        val new = phone(withHistory = false, identity = null)

        val result = new.service.import(bytes, PASSPHRASE)

        assertEquals(ImportResult.Restored(BundleKind.Full, contacts = 1, messages = 1), result)
        assertContentEquals(key, new.store.load(), "the new phone is the same person")
        assertEquals("Bobby", new.contacts.getAll().single().nickname)
        assertTrue(new.contacts.getAll().single().isFavourite, "a favourite stays a favourite")
        assertEquals("hello", new.messagesDao.getAll().single().message)
        assertEquals("u-1", new.messagesDao.getAll().single().messageUuid)
        assertEquals(1, new.conversations.members.size)
        assertEquals("Alice", new.prefs.displayName.value)
    }

    @Test
    fun `an identity bundle moves the key and leaves the history behind`() = runTest {
        val old = phone(withHistory = true)
        val bytes = old.service.export(BundleKind.Identity, PASSPHRASE)
        val new = phone(withHistory = false, identity = null)

        val result = new.service.import(bytes, PASSPHRASE)

        assertEquals(ImportResult.Restored(BundleKind.Identity, contacts = 0, messages = 0), result)
        assertContentEquals(key, new.store.load(), "still the same person")
        assertTrue(new.contacts.getAll().isEmpty(), "no history came with it")
        assertTrue(new.messagesDao.getAll().isEmpty())
    }

    @Test
    fun `a phone with a history of its own refuses an import`() = runTest {
        val bytes = phone(withHistory = true).service.export(BundleKind.Full, PASSPHRASE)
        val occupied = phone(withHistory = true)

        // Merging two histories is sync, and overwriting someone's key is worse.
        assertEquals(ImportResult.Refused(ImportRefusal.NotEmpty), occupied.service.import(bytes, PASSPHRASE))
        assertEquals(false, occupied.service.canImport())
    }

    @Test
    fun `a freshly minted key does not stand in the way of an import`() = runTest {
        // The app mints a key during startup, so an install that has never been used still
        // has one. Refusing on that alone made import unreachable on a real phone.
        val bytes = phone(withHistory = true).service.export(BundleKind.Full, PASSPHRASE)
        // A key of its own, as a fresh install would have minted.
        val minted = ByteArray(32) { 99 }
        val fresh = phone(withHistory = false, identity = minted)

        assertTrue(fresh.service.canImport())
        val result = fresh.service.import(bytes, PASSPHRASE)

        assertTrue(result is ImportResult.Restored, "but got $result")
        assertContentEquals(key, fresh.store.load(), "the minted key was replaced by the imported one")
    }

    @Test
    fun `removing the identity leaves nothing of the person behind - design 6_3`() = runTest {
        val phone = phone(withHistory = true)
        assertTrue(phone.contacts.getAll().isNotEmpty())

        phone.service.removeIdentity()

        assertNull(phone.store.load(), "the key is gone")
        assertTrue(phone.contacts.getAll().isEmpty(), "and the contacts")
        assertTrue(phone.messagesDao.getAll().isEmpty(), "and the messages")
        assertTrue(phone.conversations.allConversations().isEmpty())
        assertTrue(phone.conversations.allMembers().isEmpty())
    }

    @Test
    fun `removing the identity clears a host's relay state too - M4`() = runTest {
        // Not the user's history, but still about the people they knew: what a host held for
        // absent members, and who it had recorded as having read what.
        val phone = phone(withHistory = true)
        phone.seedRelayState()

        phone.service.removeIdentity()

        assertTrue(phone.groupRelay.held.isEmpty(), "nothing held for members")
        assertTrue(phone.groupReads.recorded.isEmpty(), "and no record of who read what")
    }

    @Test
    fun `a phone whose identity was removed can be imported into again`() = runTest {
        // The whole point of wiping the history too: an install left with rows could never
        // take a bundle back, because canImport measures emptiness by history.
        val bytes = phone(withHistory = true).service.export(BundleKind.Full, PASSPHRASE)
        val phone = phone(withHistory = true)

        phone.service.removeIdentity()

        assertTrue(phone.service.canImport())
        assertTrue(phone.service.import(bytes, PASSPHRASE) is ImportResult.Restored)
    }

    @Test
    fun `a wrong passphrase leaves the phone untouched`() = runTest {
        val bytes = phone(withHistory = true).service.export(BundleKind.Full, PASSPHRASE)
        val new = phone(withHistory = false, identity = null)

        val result = new.service.import(bytes, "a-different-passphrase")

        assertEquals(ImportResult.Unreadable(BackupFailure.CannotOpen), result)
        assertNull(new.store.load(), "no key was written")
        assertTrue(new.contacts.getAll().isEmpty(), "and no history either")
        assertTrue(new.service.canImport(), "so it can be tried again")
    }

    @Test
    fun `a file that is not a backup is reported as such`() = runTest {
        val new = phone(withHistory = false, identity = null)

        val result = new.service.import("a holiday photo".encodeToByteArray(), PASSPHRASE)

        assertEquals(ImportResult.Unreadable(BackupFailure.NotABackup), result)
    }

    @Test
    fun `the suggested file name carries the day it was made`() {
        // Including a leap day and a century leap year: the date is worked out by hand,
        // because a file name wants a day and not a locale's idea of one.
        assertEquals("bluechat-export-2026-12-27.bluechat", Phone(key) { 1_798_329_600_000 }.service.suggestedFileName())
        assertEquals("bluechat-export-2024-02-29.bluechat", Phone(key) { 1_709_164_800_000 }.service.suggestedFileName())
        assertEquals("bluechat-export-2000-03-01.bluechat", Phone(key) { 951_868_800_000 }.service.suggestedFileName())
        assertEquals("bluechat-export-1970-01-01.bluechat", Phone(key) { 0 }.service.suggestedFileName())
    }

    @Test
    fun `the header says what the file holds before a passphrase is asked for`() = runTest {
        val bytes = phone(withHistory = true).service.export(BundleKind.Identity, PASSPHRASE)

        assertEquals(BundleKind.Identity, BackupFile.peek(bytes)?.kind)
    }

    @Test
    fun `exporting from a phone with no identity is refused rather than writing an empty one`() = runTest {
        val empty = phone(withHistory = false, identity = null)

        val thrown = runCatching { empty.service.export(BundleKind.Identity, PASSPHRASE) }

        assertIs<IllegalStateException>(thrown.exceptionOrNull())
    }

    private companion object {
        const val PASSPHRASE = "a-long-enough-passphrase"
    }
}
