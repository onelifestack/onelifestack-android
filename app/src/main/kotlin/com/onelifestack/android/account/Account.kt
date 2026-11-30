package com.onelifestack.android.account

import com.onelifestack.android.contract.B64
import com.onelifestack.android.contract.CannotOpen
import com.onelifestack.android.contract.DataKey
import com.onelifestack.android.contract.Ed25519Sig
import com.onelifestack.android.contract.Sealed
import java.security.MessageDigest
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.util.Random

/** Typed recovery words that are malformed, fail the checksum, or do not open the account check. */
class BadWords : Exception("bad_words")

/**
 * What `GET /api/account/vault-check` said. Only a definite "there is none" is [None]; a failed request must not be
 * mapped here at all, or wrong words would be accepted.
 */
sealed interface ServerCheck {
    data object None : ServerCheck
    data class Blob(val base64: String) : ServerCheck
}

/** The account check (contract/README.md "Account check"): `ols-account-ok` sealed under the data key. */
object AccountCheck {
    private const val TEXT = "ols-account-ok"
    private const val AAD = "account-check"

    /** The blob the first device with an open vault PUTs when the server has none. */
    fun seal(root: ByteArray): String =
        B64.encode(Sealed.seal(DataKey.derive(root).key, TEXT.encodeToByteArray(), AAD))

    /**
     * Whether a root typed as words may be kept. The server answered that there is no check: accept. Otherwise the
     * check must open under the root's data key to exactly `ols-account-ok`. Never throws on server garbage.
     */
    fun acceptsRoot(root: ByteArray, check: ServerCheck): Boolean {
        val blob = when (check) {
            ServerCheck.None -> return true
            is ServerCheck.Blob -> check.base64
        }
        return try {
            Sealed.open(DataKey.derive(root).key, B64.decode(blob), AAD).contentEquals(TEXT.encodeToByteArray())
        } catch (e: CannotOpen) {
            false
        } catch (e: IllegalArgumentException) { // not base64
            false
        }
    }
}

/** Device re-bind proof (contract/README.md "Device re-bind"). */
object Rebind {
    /** Base64 Ed25519 over `ols-rebind|<userId>|<deviceId>|<atMs>`. */
    fun proof(signSeed: ByteArray, userId: String, deviceId: String, atMs: Long): String {
        require('|' !in userId && '|' !in deviceId) { "bad_id" }
        return B64.encode(Ed25519Sig.sign(signSeed, "ols-rebind|$userId|$deviceId|$atMs".encodeToByteArray()))
    }

    /**
     * The server's clock from an HTTP `Date` header (the proof's `at` must be within 5 minutes of it), or null.
     * Whole seconds only, and the server accepts only an `at` above the last accepted one: use it to correct the
     * local clock's offset, not as `at` itself, or two re-binds in the same second collide.
     */
    fun serverTimeMs(dateHeader: String?): Long? {
        if (dateHeader == null) return null
        return try {
            ZonedDateTime.parse(dateHeader.trim(), DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli()
        } catch (e: DateTimeParseException) {
            null
        }
    }
}

/** BIP-39 for a 16-byte root: 128 bits + 4 checksum bits = 12 indices of 11 bits. */
object Bip39 {
    fun toIndices(entropy: ByteArray): IntArray {
        require(entropy.size == 16) { "root must be 16 bytes" }
        val cs = (MessageDigest.getInstance("SHA-256").digest(entropy)[0].toInt() and 0xf0) ushr 4
        val bits = BitReader(entropy)
        return IntArray(12) { i -> if (i < 11) bits.take(11) else (bits.take(7) shl 4) or cs }
    }

    fun fromIndices(indices: IntArray): ByteArray {
        if (indices.size != 12 || indices.any { it !in 0..2047 }) throw BadWords()
        val out = ByteArray(17)
        var acc = 0L
        var n = 0
        var o = 0
        for (v in indices) {
            acc = (acc shl 11) or v.toLong()
            n += 11
            while (n >= 8) {
                n -= 8
                out[o++] = ((acc ushr n) and 0xff).toByte()
            }
        }
        // 132 bits: the 16 entropy bytes are out[0..15]; the 4 checksum bits are left in the low bits of acc.
        val entropy = out.copyOf(16)
        val cs = (acc and 0xf).toInt()
        val want = (MessageDigest.getInstance("SHA-256").digest(entropy)[0].toInt() and 0xf0) ushr 4
        if (cs != want) throw BadWords()
        return entropy
    }

    private class BitReader(private val bytes: ByteArray) {
        private var pos = 0
        fun take(count: Int): Int {
            var v = 0
            repeat(count) {
                val bit = (bytes[pos / 8].toInt() ushr (7 - pos % 8)) and 1
                v = (v shl 1) or bit
                pos++
            }
            return v
        }
    }
}

/**
 * A BIP-39 word list. Must be the English list `@scure/bip39` uses (to be vendored as an asset; see STATUS.md):
 * this class only checks its shape, so a wrong list would quietly give a different root.
 */
class WordList(private val words: List<String>) {
    init {
        require(words.size == 2048) { "need 2048 words" }
        require(words.zipWithNext().all { (a, b) -> a < b }) { "words must be sorted and unique" }
    }

    fun toWords(root: ByteArray): List<String> = Bip39.toIndices(root).map { words[it] }

    /** Words separated by any whitespace, any case. Unknown words or a bad checksum are [BadWords]. */
    fun toRoot(text: String): ByteArray {
        val typed = text.trim().lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
        val idx = typed.map { w -> words.binarySearch(w).also { if (it < 0) throw BadWords() } }
        return Bip39.fromIndices(idx.toIntArray())
    }
}

/** "Check three": after showing the 12 words, ask for three of them back. */
class WordQuiz private constructor(val positions: List<Int>) {
    fun check(words: List<String>, answers: List<String>): Boolean =
        answers.size == positions.size &&
            positions.zip(answers).all { (p, a) -> words[p] == a.trim().lowercase() }

    companion object {
        fun pick(random: Random): WordQuiz = WordQuiz((0 until 12).shuffled(random).take(3).sorted())
    }
}
