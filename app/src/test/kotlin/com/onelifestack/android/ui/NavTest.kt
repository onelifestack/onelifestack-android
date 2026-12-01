package com.onelifestack.android.ui

import com.onelifestack.android.account.AccountFlows
import com.onelifestack.android.account.ServerCheck
import com.onelifestack.android.account.WordQuiz
import com.onelifestack.android.net.ApiError
import com.onelifestack.android.net.TokenReply
import com.onelifestack.android.net.User
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class NavTest {
    private val acc = AccountFlows.NewAccount("t", User("u", "a@b.c"), ByteArray(16))
    private val words = List(12) { "w$it" }
    private val signIn = AccountFlows.PasswordSignIn(TokenReply("t", User("u", "a@b.c")), 1, ServerCheck.None)

    private fun target(s: Screen) = (Nav.back(s, "a@b.c") as Nav.Back.To).screen

    @Test fun backStaysWhileASignUpOrSignInStepIsStoringThings() {
        for (s in listOf(
            Screen.Create(busy = true),
            Screen.SignIn(again = false, busy = true),
            Screen.EnterWords(signIn, empty = false, busy = true),
            Screen.Quiz(acc, words, WordQuiz.pick(java.util.Random(1)), busy = true),
        )) {
            assertSame(s.toString(), Nav.Back.Stay, Nav.back(s, "a@b.c"))
        }
    }

    @Test fun backCancelsAClaimOrApproveWaitingOnTheOtherDevice() {
        assertEquals(Screen.Home("a@b.c"), target(Screen.TypeCode(busy = true)))
        assertEquals(Screen.Home("a@b.c"), target(Screen.Approve("123456", "Phone", busy = true)))
        assertEquals(Screen.Home("a@b.c"), target(Screen.Scan()))
    }

    @Test fun theNewAccountsWordsCannotBeLeftForAnotherScreenAndTheQuizGoesBackToThem() {
        assertSame(Nav.Back.Exit, Nav.back(Screen.ShowWords(acc, words), "a@b.c"))
        assertTrue(target(Screen.Quiz(acc, words, WordQuiz.pick(java.util.Random(1)))) is Screen.ShowWords)
    }

    @Test fun signInAgainNeedsTheExplicitExitAndLeavingWordsEndsTheSignIn() {
        assertSame(Nav.Back.Exit, Nav.back(Screen.SignIn(again = true), "a@b.c"))
        assertSame(Nav.Back.Stay, Nav.back(Screen.SignIn(again = true, busy = true), "a@b.c"))
        val b = Nav.back(Screen.EnterWords(signIn, empty = false), "a@b.c") as Nav.Back.To
        assertSame(signIn, b.abandon)
        assertEquals(Screen.Welcome(), b.screen)
    }

    @Test fun startScreensLeaveTheAppToTheSystem() {
        for (s in listOf(Screen.Welcome(), Screen.Home("x"), Screen.Loading, Screen.StartFailed)) {
            assertSame(s.toString(), Nav.Back.Exit, Nav.back(s, "x"))
        }
    }

    /** Review 2 (phase 2c): the join is storing the account; Back must not leave it half done. */
    @Test fun backStaysWhileAJoinIsFinishing() {
        assertSame(Nav.Back.Stay, Nav.back(Screen.Finishing, "a@b.c"))
    }

    /** Ruling 2 (phase 2c): an empty account offers only fresh words, never a field for typed ones. */
    @Test fun anEmptyAccountTakesNoTypedWords() {
        val empty = AccountFlows.PasswordSignIn(TokenReply("t", User("u", "a@b.c")), 0, ServerCheck.None)
        assertTrue(!Screen.EnterWords(empty, empty = true).takesTypedWords)
    }

    /** Second review L4: with no check there is nothing for typed words to open, so no field; with one, there is. */
    @Test fun onlyAnAccountWithACheckTakesTypedWords() {
        assertTrue(!Screen.EnterWords(signIn, empty = false).takesTypedWords) // devices, no check
        val withCheck = AccountFlows.PasswordSignIn(TokenReply("t", User("u", "a@b.c")), 1, ServerCheck.Blob("QUJD"))
        assertTrue(Screen.EnterWords(withCheck, empty = false).takesTypedWords)
    }

    @Test fun messagesArePlainWords() {
        assertEquals("That email and password don't match.", Nav.message(ApiError(401, "bad_credentials", "x"), false))
        assertEquals("Too many tries. Wait 30 seconds and try again.", Nav.message(ApiError(429, "rate_limited", "x", 30), false))
        assertEquals("No device is showing that code.", Nav.message(ApiError(404, "not_found", "x"), onCodeScreen = true))
        assertEquals("Taken", Nav.message(ApiError(400, "validation", "x", fieldErrors = mapOf("email" to "Taken")), false))
        assertEquals("This build has no server set.", Nav.message(ApiError(0, "no_server", "x"), false))
    }
}
