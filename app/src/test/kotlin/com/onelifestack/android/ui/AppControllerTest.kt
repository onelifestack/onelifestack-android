package com.onelifestack.android.ui

import com.onelifestack.android.FakeServerApi
import com.onelifestack.android.account.AccountFlows
import com.onelifestack.android.account.MemorySecrets
import com.onelifestack.android.account.WordList
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The screen glue on the fake server and virtual time (phase 2c: the review asked for model-level tests). */
class AppControllerTest {
    private val server = FakeServerApi()
    private val secrets = MemorySecrets()
    private val english = WordList.english(java.io.File("src/main/assets/bip39-english.txt").readText())
    private val root = ByteArray(16) { (it * 7).toByte() }

    private fun TestScope.controller(api: com.onelifestack.android.net.ServerApi = server) = AppController(
        api = api,
        secrets = secrets,
        name = "Test phone",
        wordList = { english },
        elapsedMs = { testScheduler.currentTime },
        scope = backgroundScope,
        dispatcher = StandardTestDispatcher(testScheduler),
        flows = AccountFlows(api, secrets, "Test phone", { 0 }, { root.copyOf() }),
    )

    @Test fun startsOnWelcomeAndCreatesAnAccountUpToItsWords() = runTest {
        val c = controller()
        c.retryStart()
        runCurrent()
        assertEquals(Screen.Welcome(), c.screen.value)
        c.create("a@b.c", "password", "A", "")
        runCurrent()
        val words = c.screen.value as Screen.ShowWords
        assertEquals(english.toWords(root), words.words)
        assertTrue(server.devices.isEmpty())
    }
}
