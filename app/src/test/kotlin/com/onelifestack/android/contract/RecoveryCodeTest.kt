package com.onelifestack.android.contract

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.SecureRandom
import java.time.LocalDate

/**
 * The recovery code and the recovery file (contract/README.md "Recovery code"), case for case with the web's
 * `vault/crypto.test.ts` and `vault/recoveryFile.test.ts`. The shared vectors run in [ContractVectorsTest].
 */
class RecoveryCodeTest {
    private val alphabet = "0123456789ABCDEFGHJKMNPQRSTVWXYZ"
    private val random = SecureRandom()
    private fun newRoot() = ByteArray(16).also(random::nextBytes)
    private fun bad(input: String, why: String = input) =
        assertEquals(why, "bad_code", assertThrows(why, BadCode::class.java) { RecoveryCode.codeToRoot(input) }.message)

    /** The vectors' roots and codes (v1.json), for the cases built on them. */
    private val vectors = listOf(
        "00000000000000000000000000000000" to "0000-0000-0000-0000-0000-0000-006X",
        "ffffffffffffffffffffffffffffffff" to "7ZZZ-ZZZZ-ZZZZ-ZZZZ-ZZZZ-ZZZZ-ZZBB",
        "52ce8ca32f794f14fc9a6cb06882393d" to "2JST-6A6B-VS9W-AFS6-KCP1-M84E-9X4X",
        "9bc37ceb142751ff5e7f2cae3e8fe6d1" to "4VRD-YEP5-17A7-ZNWZ-SCNR-Z8ZS-PHX2",
        "42a99d3e0391f59cdcf099a521a8ff73" to "22N6-EKW0-WHYP-EDSW-4SMM-GTHZ-VKTW",
    )
    private fun hex(s: String) = ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }

    @Test fun roundTrips100RandomRootsThroughA28SymbolCodeIn7GroupsOf4() {
        repeat(100) {
            val root = newRoot()
            val code = RecoveryCode.rootToCode(root)
            assertTrue(code, Regex("^[0-9A-HJKMNP-TV-Z]{4}(-[0-9A-HJKMNP-TV-Z]{4}){6}$").matches(code))
            assertArrayEquals(root, RecoveryCode.codeToRoot(code))
        }
    }

    @Test fun normalisesLookalikesCaseSpacesLineBreaksAndHyphensAnywhere() {
        for ((rootHex, code) in vectors) {
            val root = hex(rootHex)
            val plain = code.replace("-", "")
            var n = 0
            val lookalike = plain.replace("0", "O").map { c -> if (c == '1') (if (n++ % 2 == 1) 'I' else 'L') else c }.joinToString("")
            val seps = listOf("", " ", "\n", "-", "  ", "\r\n")
            val messy = lookalike.lowercase().mapIndexed { i, c -> "$c${seps[i % 6]}" }.joinToString("")
            assertArrayEquals(code, root, RecoveryCode.codeToRoot("  $messy \n"))
            assertArrayEquals(code, root, RecoveryCode.codeToRoot(plain))
        }
    }

    /**
     * The web strips JavaScript's `\s`, which is wider than Java's: a no-break space, a BOM, a tab or an ideographic
     * space pasted with the code is ignored on both, so a code read on one is read the same on the other.
     */
    @Test fun ignoresTheSameWhitespaceAsTheWeb() {
        val (rootHex, code) = vectors[2]
        for (ws in listOf(" ", "﻿", "\t", "\u000b", "\u000c", " ", "　", " ", " ")) {
            assertArrayEquals("U+%04X".format(ws[0].code), hex(rootHex), RecoveryCode.codeToRoot(code.replace("-", ws)))
        }
        bad(code.replace("-", "_"), "an underscore is not a separator")
        bad(code.replace("-", "​"), "a zero-width space is not whitespace in JavaScript either")
    }

    // A changed data symbol makes a different root, whose check symbols match the typed ones about 1 time in 1024 (10
    // bits); a changed check symbol is always caught. So this pins the fixed vectors, not every possible typo.
    @Test fun rejectsTheNextSymbolAtEachOfThe28PositionsOfEveryFixedVector() {
        for ((_, code) in vectors) {
            val plain = code.replace("-", "")
            for (pos in 0 until 28) {
                val next = alphabet[(alphabet.indexOf(plain[pos]) + 1) % 32]
                bad(plain.substring(0, pos) + next + plain.substring(pos + 1), "$code @$pos")
            }
        }
    }

    @Test fun rejects27Or29SymbolsUAStraySymbolAndSetTopBits() {
        val code = RecoveryCode.rootToCode(newRoot()).replace("-", "")
        bad(code.substring(1))
        bad(code + "0")
        bad("U" + code.substring(1))
        bad(code.substring(0, 5) + "*" + code.substring(6))
        bad("")
        for (top in "89ABCDEFGHJKMNPQRSTVWXYZ") bad(top + code.substring(1))
    }

    @Test fun refusesARootThatIsNot16Bytes() {
        assertThrows(IllegalArgumentException::class.java) { RecoveryCode.rootToCode(ByteArray(15)) }
    }

    @Test fun theLastGroupIsTheCodesLastFourSymbols() {
        assertEquals("9X4X", RecoveryCode.lastGroup("2JST-6A6B-VS9W-AFS6-KCP1-M84E-9X4X"))
        assertEquals(listOf("2JST", "6A6B", "VS9W", "AFS6", "KCP1", "M84E", "9X4X"), RecoveryCode.groups("2JST-6A6B-VS9W-AFS6-KCP1-M84E-9X4X"))
    }

    // ---- the recovery file (web recoveryFile.test.ts) ----

    private val code = "2JST-6A6B-VS9W-AFS6-KCP1-M84E-9X4X"
    private fun file(text: String) = text.encodeToByteArray()
    private fun badFile(bytes: ByteArray, why: String) =
        assertEquals(why, "bad_code", assertThrows(why, BadCode::class.java) { RecoveryFile.codeFrom(bytes) }.message)

    @Test fun roundTripsThroughText() {
        val root = newRoot()
        val c = RecoveryCode.rootToCode(root)
        val text = RecoveryFile.text(c, "someone@example.com", LocalDate.of(2026, 12, 1))
        assertEquals("OneLifeStack recovery code 9X4X.txt", RecoveryFile.name(code))
        val lines = text.split("\n")
        assertEquals("OneLifeStack recovery code", lines[0])
        assertTrue(text.contains("someone@example.com"))
        assertTrue(text.contains("1 December 2026"))
        assertTrue(text.contains(c))
        assertTrue(text.contains("Open your data here"))
        assertArrayEquals(root, RecoveryCode.codeToRoot(RecoveryFile.codeFrom(file(text))))
    }

    /** The same layout as the web's `recoveryFileText`, line for line, so a file made on either reads the same. */
    @Test fun hasTheWebsLayoutLineForLine() {
        assertEquals(
            listOf(
                "OneLifeStack recovery code",
                "",
                "Account: someone@example.com",
                "Made on: 1 December 2026",
                "",
                "Code: $code",
                "",
                "Keep this file private: anyone with this code and your account can open your data.",
                "To open your data on a new device, sign in and choose \"Open your data here\".",
                "Then upload this file, or type the code. Capitals and spaces don't matter.",
                "",
            ).joinToString("\n"),
            RecoveryFile.text(code, "someone@example.com", LocalDate.of(2026, 12, 1)),
        )
        assertEquals("OneLifeStack recovery code 9X4X.txt", RecoveryFile.name(code.lowercase().replace("-", " ")))
    }

    @Test fun leavesTheAccountLineOutWhenNoEmailIsKnown() {
        val text = RecoveryFile.text(code, "", LocalDate.of(2026, 12, 1))
        assertTrue(!text.contains("Account:"))
        assertTrue(text.contains("Code: $code"))
    }

    @Test fun parsesCrlfBomAndNoise() {
        val text = "﻿My notes!!\r\nOneLifeStack recovery code\r\nAccount: a.very.long.email.address@example.com\r\n" +
            "kept in the drawer, 3rd shelf\r\nCode:  " + code.lowercase() + "  (copied 2 Dec)\r\n\r\nKeep it private.\r\n"
        assertEquals(code, RecoveryFile.codeFrom(file(text)))
        assertEquals(code, RecoveryFile.codeFrom(file("code=" + code.replace("-", "") + ";")))
    }

    @Test fun readsACodeWithSpacesOrOtherSeparatorsBetweenItsGroups() {
        assertEquals(code, RecoveryFile.codeFrom(file("Code: " + code.replace("-", " ") + "\n")))
        assertEquals(code, RecoveryFile.codeFrom(file("Code:\t" + code.replace("-", " . ") + "\n")))
        assertEquals(code, RecoveryFile.codeFrom(file(code.substring(0, 19) + "\n" + code.substring(20)))) // split over two lines
    }

    @Test fun skipsARunThatIsNotACodeAndReturnsTheFirstThatIs() {
        val text = "Old code: 0000-0000-0000-0000-0000-0000-006Y (crossed out)\nNew code: $code\n"
        assertEquals(code, RecoveryFile.codeFrom(file(text)))
    }

    @Test fun rejectsOver16KB() {
        val big = "x ".repeat(8 * 1024) + code // 16 KB of noise, then the code
        badFile(file(big), "over 16 KB")
        val justFits = "x".repeat(16 * 1024 - code.length - 1) + " " + code
        assertEquals(16 * 1024, file(justFits).size)
        assertEquals(code, RecoveryFile.codeFrom(file(justFits)))
    }

    @Test fun rejectsBinary() {
        val png = byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a, 0, 0, 0, 13, 0x49, 0x48, 0x44, 0x52, 0xff.toByte(), 0xfe.toByte())
        badFile(png, "a picture")
        val withCode = byteArrayOf(0, 1, 2) + file(" $code ") + byteArrayOf(0, 0xc3.toByte())
        badFile(withCode, "random bytes around a code")
        badFile(file(" $code ") + byteArrayOf(0xc3.toByte()), "bad UTF-8 only, no NUL")
        badFile(file(" $code \u0000"), "a NUL only")
    }

    @Test fun noCodeInFile() {
        badFile(file("Shopping list\nmilk, eggs\n"), "a shopping list")
        badFile(file(code.dropLast(2)), "two symbols short")
        badFile(ByteArray(0), "empty")
    }

    /** A picker may not say how big a file is: the reader stops one byte past 16 KB and never takes more. */
    @Test fun readsAStreamOnlyUpToOneBytePast16KB() {
        var taken = 0
        val endless = object : java.io.InputStream() {
            override fun read(): Int { taken++; return 'x'.code }
        }
        badFile(RecoveryFile.readCapped(endless), "an endless stream")
        assertTrue(taken <= 16 * 1024 + 1 + 8192)
        assertEquals(16 * 1024 + 1, RecoveryFile.readCapped("y".repeat(40_000).byteInputStream()).size)
        assertEquals(code, RecoveryFile.codeFrom(RecoveryFile.readCapped(file("Code: $code\n").inputStream())))
    }
}
