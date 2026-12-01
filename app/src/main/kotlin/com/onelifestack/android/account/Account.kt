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
     * Whether [check] opens under the root's data key to exactly `ols-account-ok`. Never throws on server garbage.
     * Whether typed words may be kept at all is [WordsRule]'s call, not this one's.
     */
    fun opens(root: ByteArray, check: ServerCheck.Blob): Boolean =
        try {
            Sealed.open(DataKey.derive(root).key, B64.decode(check.base64), AAD).contentEquals(TEXT.encodeToByteArray())
        } catch (e: CannotOpen) {
            false
        } catch (e: IllegalArgumentException) { // not base64
            false
        }
}

/**
 * Typed recovery words (owner's web ruling R-P3-6, which replaces the vendored README's "when none exists the words
 * are accepted"). Only a trusted root writes the account check: the first device (no devices, no check), a root
 * received by pairing, or words verified against an existing check.
 */
object WordsRule {
    sealed interface Decision {
        /** The account is empty (no devices, no check): keep the root and write the check. */
        data object FirstDevice : Decision

        /** The check opened under these words: keep the root; the check is already there. */
        data object Verified : Decision

        /** `bad_words`: the check does not open; `no_account_check`: devices but no check, so nothing to verify. */
        data class Refused(val code: String) : Decision
    }

    /**
     * [otherDevices] is the count from a successful `GET /api/devices`, read before this phone registers itself
     * (or it would count itself). A failed request must not reach here.
     */
    fun decide(root: ByteArray, otherDevices: Int, check: ServerCheck): Decision = when (check) {
        is ServerCheck.Blob -> if (AccountCheck.opens(root, check)) Decision.Verified else Decision.Refused(BAD_WORDS)
        ServerCheck.None -> if (otherDevices == 0) Decision.FirstDevice else Decision.Refused(NO_ACCOUNT_CHECK)
    }

    const val BAD_WORDS = "bad_words"
    const val NO_ACCOUNT_CHECK = "no_account_check"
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
 * A BIP-39 word list. The app uses the English list `@scure/bip39` ships, in `assets/bip39-english.txt` ([english]
 * checks it against the canonical SHA-256); the constructor only checks the shape.
 */
class WordList(private val words: List<String>) {
    companion object {
        /** SHA-256 of the canonical BIP-39 english.txt (2048 words, each followed by `\n`). */
        const val ENGLISH_SHA256 = "2f5eed53a4727b4bf8880d8f3f199efc90e58503646d9ff8eff3a2ed3b24dbda"
        const val ASSET = "bip39-english.txt"

        /** Parses the asset's text (any line endings) and refuses anything but the canonical English list. */
        fun english(text: String): WordList {
            val words = text.split('\n').map { it.trimEnd('\r') }.filter { it.isNotEmpty() }
            val digest = MessageDigest.getInstance("SHA-256").digest(words.joinToString("") { "$it\n" }.encodeToByteArray())
            check(digest.joinToString("") { "%02x".format(it) } == ENGLISH_SHA256) { "not the BIP-39 English list" }
            return WordList(words)
        }
    }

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
