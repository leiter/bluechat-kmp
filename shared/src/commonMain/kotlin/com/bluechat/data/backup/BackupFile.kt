package com.bluechat.data.backup

import com.bluechat.domain.backup.BackupBody
import com.bluechat.domain.backup.BundleKind
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlin.random.Random

/** Why a file could not be read. The UI needs to tell these apart; only one is the user's fault. */
enum class BackupFailure {
    /** Not one of ours, or truncated. */
    NotABackup,

    /** Ours, but from a newer app than this one. */
    TooNew,

    /** The passphrase is wrong, or the file has been altered since it was written. */
    CannotOpen,
}

sealed interface BackupReadResult {
    data class Opened(val header: BackupHeader, val body: BackupBody) : BackupReadResult
    data class Failed(val reason: BackupFailure) : BackupReadResult
}

/**
 * The plaintext front of an export file.
 *
 * Plaintext because a reader needs the salt and the iteration count *before* it can derive a
 * key, and knows [kind] before asking anyone for a passphrase. It is not unprotected: the whole
 * header is the body's associated data, so changing the iteration count or the salt makes the
 * body fail to open rather than open into something else.
 */
@Serializable
data class BackupHeader(
    val format: Int,
    val kind: BundleKind,
    val createdAt: Long,
    val kdf: String,
    val iterations: Int,
    val salt: String,
)

/**
 * Reads and writes `bluechat-export-<date>.bluechat` (M5, design §6.2).
 *
 * Layout: the magic `BLUECHAT`, two bytes of header length, the header JSON, then the sealed
 * body. Everything after the magic is length-prefixed rather than delimited, because a JSON
 * header can hold any byte a delimiter might use.
 */
@OptIn(ExperimentalEncodingApi::class)
object BackupFile {
    /** Bumped only for a change this app could not otherwise detect; [BackupBody.version] moves separately. */
    const val FORMAT = 1

    /** A private key is in here, so a short passphrase is refused outright (design §6.2). */
    const val MINIMUM_PASSPHRASE_LENGTH = 12

    private val MAGIC = "BLUECHAT".encodeToByteArray()
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val base64 = Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT)

    /** The name to offer the share sheet. [day] is `YYYY-MM-DD`. */
    fun fileNameFor(day: String): String = "bluechat-export-$day.bluechat"

    class PassphraseTooShort : IllegalArgumentException(
        "A backup passphrase must be at least $MINIMUM_PASSPHRASE_LENGTH characters.",
    )

    /**
     * @throws PassphraseTooShort rather than writing a file whose key is guessable; the caller
     *   checks first and shows a message, so this is the backstop, not the message.
     */
    fun write(
        body: BackupBody,
        kind: BundleKind,
        passphrase: String,
        createdAt: Long,
        iterations: Int = BackupCrypto.DEFAULT_ITERATIONS,
        salt: ByteArray = Random.nextBytes(BackupCrypto.SALT_BYTES),
    ): ByteArray {
        if (passphrase.length < MINIMUM_PASSPHRASE_LENGTH) throw PassphraseTooShort()
        val header = BackupHeader(
            format = FORMAT,
            kind = kind,
            createdAt = createdAt,
            kdf = BackupCrypto.KDF_NAME,
            iterations = iterations,
            salt = base64.encode(salt),
        )
        val headerBytes = json.encodeToString(header).encodeToByteArray()
        val key = BackupCrypto.deriveKey(passphrase, salt, iterations)
        val sealed = BackupCrypto.seal(key, json.encodeToString(body).encodeToByteArray(), headerBytes)
        return MAGIC + lengthOf(headerBytes.size) + headerBytes + sealed
    }

    /** The header alone, so the UI can say what the file holds before asking for a passphrase. */
    fun peek(bytes: ByteArray): BackupHeader? = split(bytes)?.first

    fun read(bytes: ByteArray, passphrase: String): BackupReadResult {
        val (header, rest) = split(bytes) ?: return BackupReadResult.Failed(BackupFailure.NotABackup)
        if (header.format > FORMAT) return BackupReadResult.Failed(BackupFailure.TooNew)
        val salt = runCatching { base64.decode(header.salt) }.getOrNull()
            ?: return BackupReadResult.Failed(BackupFailure.NotABackup)
        val headerBytes = json.encodeToString(header).encodeToByteArray()
        val key = BackupCrypto.deriveKey(passphrase, salt, header.iterations)
        val plain = BackupCrypto.open(key, rest, headerBytes)
            ?: return BackupReadResult.Failed(BackupFailure.CannotOpen)
        val body = runCatching { json.decodeFromString<BackupBody>(plain.decodeToString()) }.getOrNull()
            ?: return BackupReadResult.Failed(BackupFailure.CannotOpen)
        // A body from a shape this app does not know yet; the header's format may still be ours.
        if (body.version > BackupBody.CURRENT_VERSION) return BackupReadResult.Failed(BackupFailure.TooNew)
        return BackupReadResult.Opened(header, body)
    }

    private fun split(bytes: ByteArray): Pair<BackupHeader, ByteArray>? {
        val prefix = MAGIC.size + 2
        if (bytes.size < prefix) return null
        if (!MAGIC.indices.all { bytes[it] == MAGIC[it] }) return null
        val headerLength = ((bytes[MAGIC.size].toInt() and 0xFF) shl 8) or (bytes[MAGIC.size + 1].toInt() and 0xFF)
        if (bytes.size < prefix + headerLength) return null
        val headerBytes = bytes.copyOfRange(prefix, prefix + headerLength)
        val header = runCatching {
            json.decodeFromString<BackupHeader>(headerBytes.decodeToString())
        }.getOrNull() ?: return null
        return header to bytes.copyOfRange(prefix + headerLength, bytes.size)
    }

    private fun lengthOf(size: Int) = byteArrayOf((size shr 8).toByte(), size.toByte())
}
