package com.onelifestack.android.ui

import com.onelifestack.android.account.AccountFlows
import com.onelifestack.android.account.ServerCheck
import com.onelifestack.android.net.ApiError
import com.onelifestack.android.net.DeviceView
import com.onelifestack.android.pairing.NewDeviceDriver

/** Every screen of phase 2, as data (pure Kotlin: the rules below are JVM-tested). */
sealed interface Screen {
    data object Loading : Screen
    data object Lost : Screen

    /** Reading the stored sign-in failed in a way that may pass (not a lost key): nothing is wiped. */
    data object StartFailed : Screen
    data class Welcome(val note: String? = null) : Screen
    data class Create(val busy: Boolean = false, val error: String? = null) : Screen

    /**
     * A new account's recovery code, in 7 groups of 4, with Copy and Save recovery file. [confirmed]: shown again by
     * Back from onboarding's first step (the account is already claimed): Continue goes back to onboarding, not to
     * the confirm step, and nothing is made again.
     */
    class ShowRecovery(val acc: AccountFlows.NewAccount, val confirmed: Boolean = false, val note: String? = null) : Screen {
        val code: String = acc.code
    }

    /** Type the code's last group, or pick the recovery file just saved. [typed] is kept across Back. */
    class ConfirmRecovery(
        val acc: AccountFlows.NewAccount,
        val typed: String = "",
        val busy: Boolean = false,
        val error: String? = null,
    ) : Screen {
        val code: String = acc.code
    }
    data class SignIn(val again: Boolean, val email: String = "", val busy: Boolean = false, val error: String? = null) : Screen

    /** [empty]: the account has no devices and no check, so only "make a new code" is offered (ruling 2). */
    class EnterRecovery(val signIn: AccountFlows.PasswordSignIn, val empty: Boolean, val busy: Boolean = false, val error: String? = null) : Screen {
        /** A typed code needs an account check to open (ruling 2): without one, the field could only ever fail. */
        val takesTypedCode: Boolean get() = signIn.check is ServerCheck.Blob
    }
    data class ShowCode(val state: NewDeviceDriver.State, val error: String? = null) : Screen

    /** The pairing delivered the root and token; this phone is storing and registering them. No Cancel. */
    data object Finishing : Screen

    /**
     * [note]: something the person should know, e.g. this phone's key doesn't match the account. [today]: this
     * phone's screen time today, once read. [usageOff]: Usage Access is off (never granted, or revoked), so Home says
     * so instead of showing missing time as none.
     */
    data class Home(
        val email: String,
        val note: String? = null,
        val today: com.onelifestack.android.usage.Today? = null,
        val usageOff: Boolean = false,
        /** The last read of screen time failed: say so rather than wait forever. */
        val readFailed: Boolean = false,
        /** Usage Access is on but nothing has been read yet (e.g. the phone isn't registered yet). */
        val notCountedYet: Boolean = false,
    ) : Screen

    /**
     * One onboarding step (spec 5.7); [name] the suggested or chosen device name; [note] e.g. "not on yet".
     * [canGoBack]: every step after the first shows Back (owner, 2026-12-01). [picked]: the starters chosen before,
     * kept when Back returns to that step (null: none chosen yet, so the defaults).
     */
    data class Onboard(
        val step: com.onelifestack.android.onboarding.Onboarding.Step,
        val name: String = "",
        val note: String? = null,
        val busy: Boolean = false,
        val canGoBack: Boolean = false,
        val picked: Set<String>? = null,
    ) : Screen
    data class Devices(val list: List<DeviceView>? = null, val error: String? = null, val note: String? = null) : Screen
    data class TypeCode(val busy: Boolean = false, val error: String? = null) : Screen
    data class Scan(val error: String? = null) : Screen
    data class Approve(val digits: String, val deviceName: String, val busy: Boolean = false, val error: String? = null) : Screen

    /** Screens that show or take the recovery code: kept out of screenshots and Recents. */
    val secret: Boolean get() = this is ShowRecovery || this is ConfirmRecovery || this is EnterRecovery
}

/** Durations as Home writes them. */
object TimeText {
    /** "0 min", "45 min", "1 h", "2 h 05 min" (whole minutes, rounded down). */
    fun duration(seconds: Long): String {
        val m = seconds.coerceAtLeast(0) / 60
        return when {
            m < 60 -> "$m min"
            m % 60 == 0L -> "${m / 60} h"
            else -> "${m / 60} h %02d min".format(m % 60)
        }
    }
}

object Nav {
    sealed interface Back {
        /** A step is storing things: Back is swallowed until it ends. */
        data object Stay : Back

        /** A screen the app may start on: Back goes to the system, which closes the app. */
        data object Exit : Back

        /** Cancel any running step, end [abandon]'s sign-in if set, and show [screen]. */
        class To(val screen: Screen, val abandon: AccountFlows.PasswordSignIn? = null) : Back

        /**
         * An onboarding step after the first: the step before it, with what was entered there (the controller reads
         * it off the main thread). Never makes anything again: the first step goes back to the same recovery code.
         */
        data object PreviousStep : Back
    }

    fun back(s: Screen, email: String): Back = when (s) {
        // a sign-up or sign-in step is storing things: let it finish rather than leave it half done
        is Screen.Create -> if (s.busy) Back.Stay else Back.To(Screen.Welcome())
        // Sign in again keeps the account on the phone: leaving it for Welcome needs "Use another account"
        is Screen.SignIn -> when {
            s.busy -> Back.Stay
            s.again -> Back.Exit
            else -> Back.To(Screen.Welcome())
        }
        is Screen.EnterRecovery -> if (s.busy) Back.Stay else Back.To(Screen.Welcome(), abandon = s.signIn)
        // the same account and code: Back never makes a new root
        is Screen.ConfirmRecovery -> if (s.busy) Back.Stay else Back.To(Screen.ShowRecovery(s.acc))
        // the account exists with this code only, so this is the first step: the app may close, but going back to
        // Create would mean a second account (spec: a step whose work can't be undone is the first step)
        is Screen.ShowRecovery -> Back.Exit
        // a claim or an approve may be waiting on the other device: Back cancels it
        is Screen.Devices, is Screen.TypeCode, is Screen.Scan, is Screen.Approve -> Back.To(Screen.Home(email))
        // a joined account is being stored: leaving now would leave it half kept
        Screen.Finishing -> Back.Stay
        is Screen.ShowCode, is Screen.Lost -> Back.To(Screen.Welcome())
        // every step after the first goes back one step, entries kept; the first (a QR or code join's name) leaves the app
        is Screen.Onboard -> when {
            s.busy -> Back.Stay
            s.canGoBack -> Back.PreviousStep
            else -> Back.Exit
        }
        is Screen.Home, is Screen.Loading, is Screen.Welcome, is Screen.StartFailed -> Back.Exit
    }

    /** Plain words for a failed call. [onCodeScreen]: a 404 then means nobody shows that code. */
    fun message(e: ApiError, onCodeScreen: Boolean): String = when {
        e.code == "no_server" -> "This build has no server set."
        e.status == 0 -> e.message ?: "Can't reach OneLifeStack."
        e.status == 429 -> "Too many tries. Wait ${e.retryAfterSeconds?.let { "$it seconds" } ?: "a little"} and try again."
        e.code == "bad_credentials" -> "That email and password don't match."
        e.code == "account_locked" -> "Too many wrong passwords. Wait 15 minutes and try again."
        e.code == "expired" -> "That code has expired. Ask for a new one."
        e.code == "already_claimed" -> "That code was already used. Ask for a new one."
        e.status == 404 && onCodeScreen -> "No device is showing that code."
        e.code == "no_device" -> "Finish setting up this phone before adding another device."
        e.code == "invite_required" -> "This server needs an invite to sign up."
        e.code == "registration_closed" -> "This server isn't taking new accounts."
        e.fieldErrors.isNotEmpty() -> e.fieldErrors.values.joinToString("\n")
        else -> e.message ?: "Something went wrong. Try again."
    }
}
