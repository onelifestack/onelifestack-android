package com.onelifestack.android.ui

import com.onelifestack.android.account.AccountFlows
import com.onelifestack.android.account.ServerCheck
import com.onelifestack.core.net.ApiError
import com.onelifestack.android.net.TokenReply
import com.onelifestack.android.net.User
import com.onelifestack.android.onboarding.Onboarding.Step
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class NavTest {
    private val acc = AccountFlows.NewAccount("t", User("u", "a@b.c"), ByteArray(16))
    private val signIn = AccountFlows.PasswordSignIn(TokenReply("t", User("u", "a@b.c")), 1, ServerCheck.None)

    private fun target(s: Screen) = (Nav.back(s, "a@b.c") as Nav.Back.To).screen

    @Test fun backStaysWhileASignUpOrSignInStepIsStoringThings() {
        for (s in listOf(
            Screen.SignIn(again = false, busy = true),
            Screen.EnterRecovery(signIn, empty = false, busy = true),
            Screen.ConfirmRecovery(acc, busy = true),
            Screen.Onboard(Step.USAGE, canGoBack = true, busy = true),
        )) {
            assertSame(s.toString(), Nav.Back.Stay, Nav.back(s, "a@b.c"))
        }
    }

    @Test fun backCancelsAClaimOrApproveWaitingOnTheOtherDevice() {
        assertEquals(Screen.Home("a@b.c"), target(Screen.TypeCode(busy = true)))
        assertEquals(Screen.Home("a@b.c"), target(Screen.Approve("123456", "Phone", busy = true)))
        assertEquals(Screen.Home("a@b.c"), target(Screen.Scan()))
    }

    /**
     * The new account exists with this code only, so the code screen is the first step: it never goes back to Create
     * (a second account, a second root). The confirm step goes back to the same account's code, its typing dropped.
     * (Was "theNewAccountsWordsCannotBeLeft…AndTheQuizGoesBackToThem": the code replaced the words, owner 2026-12-01.)
     */
    @Test fun theNewAccountsCodeIsTheFirstStepAndTheConfirmStepGoesBackToTheSameCode() {
        assertSame(Nav.Back.Exit, Nav.back(Screen.ShowRecovery(acc), "a@b.c"))
        assertSame(Nav.Back.Exit, Nav.back(Screen.ShowRecovery(acc, confirmed = true), "a@b.c"))
        val back = target(Screen.ConfirmRecovery(acc, typed = "9X4X")) as Screen.ShowRecovery
        assertSame(acc, back.acc)
        assertEquals(acc.code, back.code)
    }

    @Test fun signInAgainNeedsTheExplicitExitAndLeavingTheCodeStepEndsTheSignIn() {
        assertSame(Nav.Back.Exit, Nav.back(Screen.SignIn(again = true), "a@b.c"))
        assertSame(Nav.Back.Stay, Nav.back(Screen.SignIn(again = true, busy = true), "a@b.c"))
        val b = Nav.back(Screen.EnterRecovery(signIn, empty = false), "a@b.c") as Nav.Back.To
        assertSame(signIn, b.abandon)
        assertEquals(Screen.Welcome(), b.screen)
    }

    /**
     * Owner, 2026-12-01: Back on every onboarding step after the first. (Was: Back on any onboarding step left the
     * app.) The first step (a QR or code join's name) still leaves the app.
     */
    @Test fun everyOnboardingStepAfterTheFirstGoesBackOneStep() {
        for (step in listOf(Step.NAME, Step.USAGE, Step.NOTIFICATIONS, Step.STARTERS, Step.SYNC)) {
            assertSame(step.name, Nav.Back.PreviousStep, Nav.back(Screen.Onboard(step, canGoBack = true), "a@b.c"))
        }
        assertSame(Nav.Back.Exit, Nav.back(Screen.Onboard(Step.NAME, canGoBack = false), "a@b.c"))
    }

    @Test fun startScreensLeaveTheAppToTheSystem() {
        for (s in listOf(Screen.Welcome(), Screen.Home("x"), Screen.Loading, Screen.StartFailed)) {
            assertSame(s.toString(), Nav.Back.Exit, Nav.back(s, "x"))
        }
    }

    /** Phase 1b: Back from the sign-in screen while the browser is open goes to Welcome; Lost goes there too. */
    @Test fun backFromAWaitingSignInOrLostGoesToWelcome() {
        assertEquals(Screen.Welcome(), target(Screen.SignIn(again = false, waiting = true)))
        assertEquals(Screen.Welcome(), target(Screen.Lost))
    }

    /** Ruling 2 (phase 2c): an empty account offers only a fresh code, never a field for a typed one. */
    @Test fun anEmptyAccountTakesNoTypedCode() {
        val empty = AccountFlows.PasswordSignIn(TokenReply("t", User("u", "a@b.c")), 0, ServerCheck.None)
        assertTrue(!Screen.EnterRecovery(empty, empty = true).takesTypedCode)
    }

    /** Second review L4: with no check there is nothing for a typed code to open, so no field; with one, there is. */
    @Test fun onlyAnAccountWithACheckTakesATypedCode() {
        assertTrue(!Screen.EnterRecovery(signIn, empty = false).takesTypedCode) // devices, no check
        val withCheck = AccountFlows.PasswordSignIn(TokenReply("t", User("u", "a@b.c")), 1, ServerCheck.Blob("QUJD"))
        assertTrue(Screen.EnterRecovery(withCheck, empty = false).takesTypedCode)
    }

    @Test fun theScreensThatShowOrTakeTheCodeAreKeptOutOfScreenshots() {
        assertTrue(Screen.ShowRecovery(acc).secret)
        assertTrue(Screen.ConfirmRecovery(acc).secret)
        assertTrue(Screen.EnterRecovery(signIn, empty = false).secret)
        assertTrue(!Screen.Home("a@b.c").secret)
    }

    /** Phase 5: the tabs go back to Home; a screen inside a tab goes back to its tab. */
    @Test fun tabsGoBackHomeAndScreensInsideATabGoBackToIt() {
        for (s in listOf(Screen.Time(), Screen.Reminders(), Screen.Settings(), Screen.Devices())) {
            assertEquals(s.toString(), Screen.Home("a@b.c"), target(s))
        }
        assertTrue(target(Screen.AppDetail("yt", "YouTube", "2026-03-10")) is Screen.Time)
        assertEquals("2026-03-10", (target(Screen.AppDetail("yt", "YouTube", "2026-03-10")) as Screen.Time).date)
        assertTrue(target(Screen.EditReminder(null, ReminderForm())) is Screen.Reminders)
        assertSame(Nav.Back.Stay, Nav.back(Screen.EditReminder(null, ReminderForm(), busy = true), "a@b.c"))
        assertTrue(target(Screen.RecoveryCodeShown("AAAA", "a@b.c")) is Screen.Settings)
    }

    @Test fun eachScreenBelongsToItsTab() {
        assertEquals(Tab.HOME, Screen.Home("x").tab)
        assertEquals(Tab.TIME, Screen.AppDetail("yt", "YouTube", null).tab)
        assertEquals(Tab.REMINDERS, Screen.EditReminder(null, ReminderForm()).tab)
        assertEquals(Tab.DEVICES, Screen.TypeCode().tab)
        assertEquals(Tab.SETTINGS, Screen.RecoveryCodeShown("AAAA", "a@b.c").tab)
        assertEquals(null, Screen.Welcome().tab)
        assertEquals(null, Screen.Onboard(Step.USAGE).tab)
    }

    @Test fun theRecoveryCodeInSettingsIsKeptOutOfScreenshots() = assertTrue(Screen.RecoveryCodeShown("AAAA", "a@b.c").secret)

    @Test fun messagesArePlain() {
        assertEquals("That email and password don't match.", Nav.message(ApiError(401, "bad_credentials", "x"), false))
        assertEquals("Too many tries. Wait 30 seconds and try again.", Nav.message(ApiError(429, "rate_limited", "x", 30), false))
        assertEquals("No device is showing that code.", Nav.message(ApiError(404, "not_found", "x"), onCodeScreen = true))
        assertEquals("Taken", Nav.message(ApiError(400, "validation", "x", fieldErrors = mapOf("email" to "Taken")), false))
        assertEquals("This build has no server set.", Nav.message(ApiError(0, "no_server", "x"), false))
    }

    /** "More from OneLifeStack" is reached from Welcome or Settings; Back goes where it came from. */
    @Test fun theFamilyListGoesBackToWhereItCameFrom() {
        assertEquals(Screen.Welcome(), (Nav.back(Screen.Family(), "x") as Nav.Back.To).screen)
        assertEquals(Screen.Settings(), (Nav.back(Screen.Family(Screen.Settings()), "x") as Nav.Back.To).screen)
        assertEquals(Tab.SETTINGS, Screen.Family(Screen.Settings()).tab)
        assertEquals(null, Screen.Family().tab)
    }
}
