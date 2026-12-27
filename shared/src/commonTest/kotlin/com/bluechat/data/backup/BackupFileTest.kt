package com.bluechat.data.backup

import com.bluechat.domain.backup.BackupBody
import com.bluechat.domain.backup.BackupContact
import com.bluechat.domain.backup.BackupIdentity
import com.bluechat.domain.backup.BackupMessage
import com.bluechat.domain.backup.BundleKind
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class BackupFileTest {

    // Real PBKDF2 at 210k iterations takes seconds; the tests prove the format, not the cost.
    private val fast = 1_000
    private val passphrase = "a-long-enough-passphrase"

    private fun body(messages: List<BackupMessage> = emptyList()) = BackupBody(
        identity = BackupIdentity(privateKey = "cHJpdmF0ZS1rZXktYnl0ZXM", displayName = "Alice"),
        contacts = listOf(BackupContact(contactId = "bob", nickname = "Bob", isFavourite = true)),
        messages = messages,
    )

    private fun write(b: BackupBody = body(), kind: BundleKind = BundleKind.Full) =
        BackupFile.write(b, kind, passphrase, createdAt = 1_700_000_000_000, iterations = fast)

    @Test
    fun `a bundle survives a round trip`() {
        val original = body(listOf(BackupMessage("bob", "hello", isFromLocalUser = true, timestamp = 42)))

        val opened = assertIs<BackupReadResult.Opened>(BackupFile.read(write(original), passphrase))

        assertEquals(original, opened.body)
        assertEquals(BundleKind.Full, opened.header.kind)
        assertEquals(BackupCrypto.KDF_NAME, opened.header.kdf)
    }

    @Test
    fun `the wrong passphrase does not open it`() {
        val result = BackupFile.read(write(), "a-long-enough-passphraze")

        assertEquals(BackupReadResult.Failed(BackupFailure.CannotOpen), result)
    }

    @Test
    fun `the body is not in the file in the clear`() {
        val bytes = write(body(listOf(BackupMessage("bob", "a secret", isFromLocalUser = true, timestamp = 1))))

        assertTrue("a secret" !in bytes.decodeToString(), "the message body is readable in the file")
        assertTrue("cHJpdmF0ZS1rZXktYnl0ZXM" !in bytes.decodeToString(), "the private key is readable in the file")
    }

    @Test
    fun `the header can be read before anyone is asked for a passphrase`() {
        val header = BackupFile.peek(write(kind = BundleKind.Identity))

        assertEquals(BundleKind.Identity, header?.kind)
        assertEquals(1_700_000_000_000, header?.createdAt)
    }

    @Test
    fun `an altered header makes the body refuse to open`() {
        // The header is the body's associated data, so winding the iteration count down to
        // make a guess cheaper breaks the file instead of weakening it.
        val weakened = withHeaderText(write()) { it.replace("\"iterations\":$fast", "\"iterations\":${fast - 1}") }

        val result = BackupFile.read(weakened, passphrase)

        assertNotEquals(BackupReadResult.Failed(BackupFailure.NotABackup), result, "the header still parses")
        assertEquals(BackupReadResult.Failed(BackupFailure.CannotOpen), result)
    }

    @Test
    fun `something that is not a backup is refused`() {
        assertEquals(
            BackupReadResult.Failed(BackupFailure.NotABackup),
            BackupFile.read("just a text file".encodeToByteArray(), passphrase),
        )
        assertNull(BackupFile.peek(ByteArray(3)))
    }

    @Test
    fun `a truncated file is refused rather than half read`() {
        val bytes = write()

        assertEquals(
            BackupReadResult.Failed(BackupFailure.NotABackup),
            BackupFile.read(bytes.copyOfRange(0, 12), passphrase),
        )
    }

    @Test
    fun `a file from a newer app says so instead of failing to open`() {
        val bumped = withHeaderText(write()) { it.replace("\"format\":1", "\"format\":9") }

        assertEquals(BackupReadResult.Failed(BackupFailure.TooNew), BackupFile.read(bumped, passphrase))
    }

    @Test
    fun `a short passphrase is refused - the file holds a private key`() {
        assertFailsWith<BackupFile.PassphraseTooShort> {
            BackupFile.write(body(), BundleKind.Full, "short", createdAt = 0, iterations = fast)
        }
    }

    @Test
    fun `two exports of the same thing differ - the salt is fresh each time`() {
        assertFalse(write().contentEquals(write()))
    }

    private fun assertFalse(value: Boolean) = assertTrue(!value)

    /**
     * Rewrites the header and fixes its length prefix, leaving the sealed body's bytes alone.
     * Reading the whole file into a String and back does not work: the body is not UTF-8, and
     * the invalid bytes come back as replacement characters.
     */
    private fun withHeaderText(bytes: ByteArray, transform: (String) -> String): ByteArray {
        val magic = 8
        val length = ((bytes[magic].toInt() and 0xFF) shl 8) or (bytes[magic + 1].toInt() and 0xFF)
        val start = magic + 2
        val header = transform(bytes.copyOfRange(start, start + length).decodeToString()).encodeToByteArray()
        return bytes.copyOfRange(0, magic) +
            byteArrayOf((header.size shr 8).toByte(), header.size.toByte()) +
            header +
            bytes.copyOfRange(start + length, bytes.size)
    }
}
