package com.bluechat.data.identity

import com.bluechat.data.ble.RememberedSession
import kotlin.concurrent.atomics.AtomicLong
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.concurrent.atomics.fetchAndIncrement
import kotlin.io.encoding.Base64

/**
 * The keys of one sealed link (F1, `doc/design-f1-encryption.md` §3-4), and its two counters.
 *
 * Sealing may run on any thread (a client's sends are not serialised), so the send counter is
 * atomic. Opening runs where the link's frames are decoded, one at a time, like [LinkGate].
 */
@OptIn(ExperimentalAtomicApi::class)
internal class LinkSession private constructor(
    private val sendKeyRaw: ByteArray,
    private val receiveKeyRaw: ByteArray,
    /** Bumped on every relaunch that resumes this link; the send counter starts above it. */
    private val epoch: Int,
) {
    private val sendKey = SessionCrypto.SealingKey(sendKeyRaw)
    private val receiveKey = SessionCrypto.SealingKey(receiveKeyRaw)
    private val nextSendSeq = AtomicLong(epoch.toLong() shl 32)
    private val window = ReplayWindow()

    /** One box for [plaintext]: the counter it went under, and nonce ‖ ciphertext ‖ tag. */
    fun seal(plaintext: ByteArray): Pair<Long, ByteArray> {
        val seq = nextSendSeq.fetchAndIncrement()
        return seq to sendKey.seal(plaintext, associatedData(seq))
    }

    /** The plaintext, or why not: a counter seen before or too old, or a box that does not open. */
    fun open(seq: Long, box: ByteArray): Result<ByteArray> {
        if (!window.isFresh(seq)) return Result.failure(IllegalStateException("replayed or too old (seq $seq)"))
        val plaintext = receiveKey.open(box, associatedData(seq))
            ?: return Result.failure(IllegalStateException("box that does not open (seq $seq)"))
        window.mark(seq)
        return Result.success(plaintext)
    }

    /** What a relaunched process needs to carry on: both keys, and the epoch it is in. */
    fun export() = RememberedSession(
        sendKey = base64.encode(sendKeyRaw),
        receiveKey = base64.encode(receiveKeyRaw),
        epoch = epoch,
    )

    companion object {
        private const val SALT = "bluechat-f1-v1"
        private val base64 = Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT)

        /**
         * Both directions' keys from the X25519 [secret]. The two public keys are sorted, so
         * both sides agree on which half is whose without knowing who is client or server.
         */
        fun derive(secret: ByteArray, ownPublicKey: ByteArray, peerPublicKey: ByteArray): LinkSession? {
            val order = compareUnsigned(ownPublicKey, peerPublicKey)
            if (order == 0) return null // our own key echoed back: not a peer
            val (lo, hi) = if (order < 0) ownPublicKey to peerPublicKey else peerPublicKey to ownPublicKey
            val keys = SessionCrypto.hkdfSha256(secret, SALT.encodeToByteArray(), lo + hi, 2 * SessionCrypto.KEY_BYTES)
            val loKey = keys.copyOfRange(0, SessionCrypto.KEY_BYTES)
            val hiKey = keys.copyOfRange(SessionCrypto.KEY_BYTES, 2 * SessionCrypto.KEY_BYTES)
            return if (order < 0) LinkSession(loKey, hiKey, epoch = 0) else LinkSession(hiKey, loKey, epoch = 0)
        }

        /** The session of a link carried over a relaunch, one epoch on. `null` if malformed. */
        fun resume(remembered: RememberedSession): LinkSession? {
            val send = runCatching { base64.decode(remembered.sendKey) }.getOrNull()
            val receive = runCatching { base64.decode(remembered.receiveKey) }.getOrNull()
            if (send?.size != SessionCrypto.KEY_BYTES || receive?.size != SessionCrypto.KEY_BYTES) return null
            return LinkSession(send, receive, remembered.epoch + 1)
        }

        private fun associatedData(seq: Long) = ByteArray(8) { i -> (seq ushr (56 - 8 * i)).toByte() }

        private fun compareUnsigned(a: ByteArray, b: ByteArray): Int {
            for (i in 0 until minOf(a.size, b.size)) {
                val d = (a[i].toInt() and 0xff) - (b[i].toInt() and 0xff)
                if (d != 0) return d
            }
            return a.size - b.size
        }
    }
}

/**
 * Which counters arrived among the last [SIZE]: each is accepted once, and none older than
 * that. Frames of two messages sent at once may arrive in the other order, so a strictly
 * increasing counter would drop the second.
 */
internal class ReplayWindow {
    private var highest = -1L
    private var seen = 0UL // bit i: highest - i arrived

    fun isFresh(seq: Long): Boolean {
        if (seq < 0) return false
        if (seq > highest) return true
        val age = highest - seq
        return age < SIZE && (seen and (1UL shl age.toInt())) == 0UL
    }

    fun mark(seq: Long) {
        if (seq > highest) {
            val shift = seq - highest
            seen = if (shift >= SIZE) 0UL else seen shl shift.toInt()
            seen = seen or 1UL
            highest = seq
        } else {
            seen = seen or (1UL shl (highest - seq).toInt())
        }
    }

    companion object {
        const val SIZE = 64
    }
}
