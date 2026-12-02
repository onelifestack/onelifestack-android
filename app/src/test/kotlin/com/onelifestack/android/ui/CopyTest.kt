package com.onelifestack.android.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Issue #15 (owner, 2026-12-01): the recovery code replaced the words, so no copy anywhere says "words" (or
 * "word"), and the screens call it the "recovery code". A source check: every string literal in the app's Kotlin and
 * every string resource. Comments and identifiers are not copy (`KeyboardCapitalization.Words` is a keyboard mode).
 */
class CopyTest {
    private val main = File("src/main")
    private val literal = Regex("\"(?:[^\"\\\\]|\\\\.)*\"")
    private val word = Regex("\\bwords?\\b", RegexOption.IGNORE_CASE)

    private fun kotlinLiterals(): List<Pair<String, String>> =
        main.walkTopDown().filter { it.isFile && it.extension == "kt" }.flatMap { f ->
            f.readLines().withIndex().flatMap { (i, line) ->
                val code = line.trimStart()
                if (code.startsWith("//") || code.startsWith("*") || code.startsWith("/*")) {
                    emptyList()
                } else {
                    literal.findAll(line.substringBefore(" // ")).map { "${f.name}:${i + 1}" to it.value }.toList()
                }
            }
        }.toList()

    private fun resourceStrings(): List<Pair<String, String>> =
        main.resolve("res").walkTopDown().filter { it.isFile && it.extension == "xml" }.flatMap { f ->
            Regex("<string[^>]*>(.*?)</string>", RegexOption.DOT_MATCHES_ALL).findAll(f.readText()).map { f.name to it.groupValues[1] }
        }.toList()

    @Test fun noCopySaysWords() {
        val all = kotlinLiterals() + resourceStrings()
        assertTrue("the check found the app's copy", all.size > 100)
        val hits = all.filter { word.containsMatchIn(it.second) }.map { "${it.first} ${it.second}" }
        assertEquals(emptyList<String>(), hits)
    }

    @Test fun theScreensCallItTheRecoveryCode() {
        val screens = kotlinLiterals().filter { it.first.startsWith("Screens.kt") }.map { it.second }
        assertTrue(screens.any { it.contains("Your recovery code") })
        assertTrue(screens.any { it.contains("Save recovery file") })
        assertTrue(screens.any { it.contains("Open recovery file") })
    }

    @Test fun theWordListIsGone() {
        assertTrue(!File("src/main/assets/bip39-english.txt").exists())
        val bip = Regex("bip-?39|mnemonic|WordList", RegexOption.IGNORE_CASE)
        val left = main.walkTopDown().filter { it.isFile && it.extension == "kt" }.filter { bip.containsMatchIn(it.readText()) }.map { it.name }.toList()
        assertEquals(emptyList<String>(), left)
    }
}
