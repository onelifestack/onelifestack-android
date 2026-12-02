package com.onelifestack.android.contract

import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.security.MessageDigest
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

/** A typed or uploaded recovery code that isn't one (wrong symbol, length, top bits or check; no code in a file). */
class BadCode : Exception("bad_code")

/**
 * The recovery code (contract/README.md "Recovery code"; the web's `vault/crypto.ts` `rootToCode`/`codeToRoot`): the
 * 16-byte root as 26 Crockford base32 symbols, big-endian (130 bits, the top 2 zero), then 2 check symbols (the first
 * 10 bits of SHA-256(root)), shown as 7 groups of 4 joined by `-`. It replaced the recovery words (owner, 2026-12-01).
 */
object RecoveryCode {
    const val ALPHABET = "0123456789ABCDEFGHJKMNPQRSTVWXYZ"
    const val SYMBOLS = 28

    /**
     * What a code may carry and still be read: hyphens and JavaScript's `\s` (the web strips `/[\s-]+/g`), spelled out
     * because Java's `\s` is ASCII only. So a code with a no-break space or a BOM pasted in reads the same on both.
     */
    private val IGNORED = Regex("[\\-\\t\\n\\u000B\\f\\r \\u00A0\\u1680\\u2000-\\u200A\\u2028\\u2029\\u202F\\u205F\\u3000\\uFEFF]+")

    /** First 10 bits of SHA-256(root), as two symbols. */
    private fun checkSymbols(root: ByteArray): String {
        val hash = MessageDigest.getInstance("SHA-256").digest(root)
        val bits = ((hash[0].toInt() and 0xff) shl 2) or ((hash[1].toInt() and 0xff) ushr 6)
        return "${ALPHABET[bits ushr 5]}${ALPHABET[bits and 31]}"
    }

    fun rootToCode(root: ByteArray): String {
        require(root.size == 16) { "bad_root" }
        val sb = StringBuilder(SYMBOLS)
        // 130 bits = 2 zero bits + 128 root bits; 5 at a time from the left
        for (i in 0 until 26) {
            var v = 0
            for (b in 0 until 5) {
                val bit = i * 5 + b - 2
                v = (v shl 1) or (if (bit < 0) 0 else ((root[bit ushr 3].toInt() ushr (7 - (bit and 7))) and 1))
            }
            sb.append(ALPHABET[v])
        }
        sb.append(checkSymbols(root))
        return groups(sb.toString()).joinToString("-")
    }

    /**
     * Any case; hyphens and whitespace anywhere; `O` for 0 and `I` or `L` for 1. Anything else, a length other than
     * 28, set top bits or a wrong check is [BadCode], before any server or vault call.
     */
    fun codeToRoot(input: String): ByteArray {
        val plain = normalise(input)
        if (plain.length != SYMBOLS) throw BadCode()
        val values = IntArray(SYMBOLS) { i -> ALPHABET.indexOf(plain[i]).also { if (it < 0) throw BadCode() } }
        if (values[0] >= 8) throw BadCode()
        val root = ByteArray(16)
        for (i in 0 until 26) {
            for (b in 0 until 5) {
                val bit = i * 5 + b - 2
                if (bit >= 0 && ((values[i] ushr (4 - b)) and 1) == 1) {
                    root[bit ushr 3] = (root[bit ushr 3].toInt() or (1 shl (7 - (bit and 7)))).toByte()
                }
            }
        }
        if (checkSymbols(root) != plain.substring(26)) throw BadCode()
        return root
    }

    /** Typed text as code symbols: capitals, no hyphens or whitespace, `O` read as 0 and `I`/`L` as 1. Not checked. */
    fun normalise(input: String): String = input.uppercase(Locale.ROOT).replace(IGNORED, "")
        .map { c -> when (c) { 'O' -> '0'; 'I', 'L' -> '1'; else -> c } }.joinToString("")

    /** A grouped code's 7 groups (for display), from a code [rootToCode] made. */
    fun groups(code: String): List<String> = code.replace("-", "").chunked(4)

    /** The last group: names the recovery file and is what the confirm step asks for. */
    fun lastGroup(code: String): String = code.replace(IGNORED, "").takeLast(4).uppercase(Locale.ROOT)
}

/** The recovery file (contract/README.md "Recovery code"; the web's `vault/recoveryFile.ts`): plain UTF-8 text. */
object RecoveryFile {
    const val MAX_BYTES = 16 * 1024
    const val MIME = "text/plain"

    /**
     * What the "Open recovery file" picker offers: a file kept in a cloud folder may come back as
     * `application/octet-stream` or with no type at all, so any file may be picked; [codeFrom] refuses what isn't one
     * (over 16 KB, not text, no code). A new array each time (arrays are mutable).
     */
    val PICK_TYPES: Array<String> get() = arrayOf(MIME, "application/octet-stream", "*/*")

    /** Letters and digits between separators; up to this many other characters may sit between a code's groups. */
    private const val MAX_GAP = 3
    private val PIECE = Regex("[0-9A-Za-z]+")
    private val MADE_ON = DateTimeFormatter.ofPattern("d MMMM yyyy", Locale.UK)

    /** "OneLifeStack recovery code 9X4X.txt": the code's last group tells a new file from an old one. */
    fun name(code: String) = "OneLifeStack recovery code ${RecoveryCode.lastGroup(code)}.txt"

    /** The web's `recoveryFileText`, line for line; the Account line is left out when no email is known. */
    fun text(code: String, email: String, madeOn: LocalDate): String = (
        listOf("OneLifeStack recovery code", "") +
            (if (email.isNotEmpty()) listOf("Account: $email") else emptyList()) +
            listOf(
                "Made on: ${MADE_ON.format(madeOn)}",
                "",
                "Code: $code",
                "",
                "Keep this file private: anyone with this code and your account can open your data.",
                "To open your data on a new device, sign in and choose \"Open your data here\".",
                "Then upload this file, or type the code. Capitals and spaces don't matter.",
                "",
            )
        ).joinToString("\n")

    /**
     * At most [MAX_BYTES] + 1 bytes of [input] (a picker may not say how big a file is): one more than the limit is
     * enough for [codeFrom] to refuse it, and a huge or endless file is never read whole.
     */
    fun readCapped(input: InputStream): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(8192)
        while (out.size() <= MAX_BYTES) {
            val n = input.read(buf, 0, minOf(buf.size, MAX_BYTES + 1 - out.size()))
            if (n < 0) break
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    /**
     * The first run of 28 code symbols that is a real code (its check passes), in capitals as 7 groups of 4. The groups
     * may be split by dashes, spaces, dots or line breaks (up to 3 such characters between two pieces); a run that
     * isn't a code (an old one crossed out, a mistyped one) is skipped. Over [MAX_BYTES], not UTF-8 text, a NUL, or
     * no code: [BadCode].
     */
    fun codeFrom(bytes: ByteArray): String {
        if (bytes.size > MAX_BYTES) throw BadCode()
        val text = try {
            Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes)).toString()
        } catch (e: CharacterCodingException) {
            throw BadCode()
        }
        if ('\u0000' in text) throw BadCode()
        val pieces = PIECE.findAll(text).map { it.value to it.range }.toList()
        for (i in pieces.indices) {
            var plain = ""
            for (j in i until pieces.size) {
                if (j > i && pieces[j].second.first - (pieces[j - 1].second.last + 1) > MAX_GAP) break
                plain += pieces[j].first
                if (plain.length > RecoveryCode.SYMBOLS) break
                if (plain.length < RecoveryCode.SYMBOLS) continue
                val code = plain.uppercase(Locale.ROOT).chunked(4).joinToString("-")
                try {
                    RecoveryCode.codeToRoot(code)
                    return code
                } catch (e: BadCode) {
                    break // not a code: try from the next piece
                }
            }
        }
        throw BadCode()
    }
}
