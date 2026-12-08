package com.onelifestack.android.ui

import com.onelifestack.android.account.AccountFlows
import com.onelifestack.android.account.ServerCheck
import com.onelifestack.core.net.ApiError
import com.onelifestack.android.net.DeviceView

/** Every screen of phase 2, as data (pure Kotlin: the rules below are JVM-tested). */
sealed interface Screen {
    data object Loading : Screen
    data object Lost : Screen

    /** Reading the stored sign-in failed in a way that may pass (not a lost key): nothing is wiped. */
    data object StartFailed : Screen
    data class Welcome(val note: String? = null) : Screen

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
    /**
     * Sign in through the browser (phase 1b). [again]: the server ended this phone's sign-in; it keeps its key and
     * data. [waiting]: the browser is open (or was: returning without a redirect clears it).
     */
    data class SignIn(
        val again: Boolean,
        val email: String = "",
        val busy: Boolean = false,
        val error: String? = null,
        val waiting: Boolean = false,
        /** "Sign in again" because this phone was unlinked elsewhere: said on the screen. */
        val unlinked: Boolean = false,
    ) : Screen

    /** [empty]: the account has no keyed device and no check, so only "make a new code" is offered (ruling 2). */
    class EnterRecovery(val signIn: AccountFlows.PasswordSignIn, val empty: Boolean, val busy: Boolean = false, val error: String? = null) : Screen {
        /** A typed code needs an account check to open (ruling 2): without one, the field could only ever fail. */
        val takesTypedCode: Boolean get() = signIn.check is ServerCheck.Blob
    }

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
        /** Every device's day, the next reminder and today's done counts (null until read). */
        val summary: HomeSummary? = null,
        /** My Digital Well Being took screen time and reminders over: Home points there and shows neither. */
        val handedOver: Boolean = false,
        /** Handed over, and My Digital Well Being's sync is off: this phone's screen time no longer reaches the account. */
        val syncGap: Boolean = false,
    ) : Screen

    /** Screen time: a day or a week, every device stacked, missing devices hatched; [device] filters to one. */
    data class Time(
        val date: String? = null,
        val week: Boolean = false,
        val device: String? = null,
        val view: TimeView? = null,
        val devices: List<com.onelifestack.android.insights.DeviceStatus> = emptyList(),
        val error: String? = null,
    ) : Screen

    /** One app's week (from Screen time); [date] is the day or week Screen time was on. */
    data class AppDetail(val appId: String, val name: String, val date: String?, val week: com.onelifestack.android.insights.Insights.AppWeek? = null, val error: String? = null) : Screen

    data class Reminders(
        val rows: List<ReminderRow>? = null,
        val addable: List<com.onelifestack.android.onboarding.Reminder> = emptyList(),
        val error: String? = null,
        val note: String? = null,
    ) : Screen

    /**
     * The editor: [id] null for a new reminder; [devices] (id, label) to tick; [start] the form as it opened for a
     * reminder already on the account (Save sends only what changed since), null for a new one or a starter added.
     */
    data class EditReminder(
        val id: String?,
        val form: ReminderForm,
        val devices: List<Pair<String, String>> = emptyList(),
        val errors: Map<String, String> = emptyMap(),
        val busy: Boolean = false,
        val error: String? = null,
        val syncOn: Boolean = true,
        val start: ReminderForm? = null,
    ) : Screen

    /** "More from OneLifeStack": the family list. [from] is where Back goes (Welcome or Settings). */
    data class Family(val from: Screen = Welcome()) : Screen

    data class Settings(val view: SettingsView? = null, val note: String? = null, val error: String? = null, val busy: Boolean = false) : Screen

    /** The account's recovery code from Settings, after the phone's screen lock: Copy and Save recovery file. */
    data class RecoveryCodeShown(val code: String, val email: String, val note: String? = null) : Screen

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
    data class Devices(
        val list: List<DeviceView>? = null,
        val error: String? = null,
        val note: String? = null,
        val statuses: List<com.onelifestack.android.insights.DeviceStatus> = emptyList(),
        /** A rename, pause or unlink is on its way. */
        val busy: Boolean = false,
    ) : Screen
    data class TypeCode(val busy: Boolean = false, val error: String? = null) : Screen
    data class Scan(val error: String? = null) : Screen
    data class Approve(val digits: String, val deviceName: String, val busy: Boolean = false, val error: String? = null) : Screen

    /** Screens that show or take the recovery code: kept out of screenshots and Recents. */
    val secret: Boolean get() = this is ShowRecovery || this is ConfirmRecovery || this is EnterRecovery || this is RecoveryCodeShown

    /** The tab a signed-in screen belongs to (the bottom bar marks it); null outside the tabs. */
    val tab: Tab?
        get() = when (this) {
            is Home -> Tab.HOME
            is Time, is AppDetail -> Tab.TIME
            is Reminders, is EditReminder -> Tab.REMINDERS
            is Devices, is TypeCode, is Scan, is Approve -> Tab.DEVICES
            is Settings, is RecoveryCodeShown -> Tab.SETTINGS
            is Family -> if (from is Settings) Tab.SETTINGS else null
            else -> null
        }
}

/** What Settings shows (read off the main thread). */
data class SettingsView(
    val email: String,
    val displayName: String,
    val deviceName: String,
    val timezone: String,
    val timezoneSet: Boolean,
    val phoneZone: String,
    val quiet: com.onelifestack.android.reminders.QuietHours,
    val appLock: Boolean,
    val syncOn: Boolean,
    val version: String,
)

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
        // a sign-in step is storing things: let it finish rather than leave it half done.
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
        // the tabs go back to Home; a screen inside a tab to its tab (the controller reloads it)
        is Screen.Time, is Screen.Reminders, is Screen.Settings -> Back.To(Screen.Home(email))
        is Screen.AppDetail -> Back.To(Screen.Time(date = s.date))
        is Screen.EditReminder -> if (s.busy) Back.Stay else Back.To(Screen.Reminders())
        is Screen.RecoveryCodeShown -> Back.To(Screen.Settings())
        is Screen.Lost -> Back.To(Screen.Welcome())
        is Screen.Family -> Back.To(s.from)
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
        e.code == "pkce_claimer" -> com.onelifestack.android.pairing.PairingFailed.PKCE_CLAIMER
        e.code == "claimer_gone" -> com.onelifestack.android.pairing.PairingFailed("claimer_gone").plain
        e.status == 404 && onCodeScreen -> "No device is showing that code."
        e.code == "no_device" -> "Finish setting up this phone before adding another device."
        e.code == "invite_required" -> "This server needs an invite to sign up."
        e.code == "registration_closed" -> "This server isn't taking new accounts."
        e.fieldErrors.isNotEmpty() -> e.fieldErrors.values.joinToString("\n")
        else -> e.message ?: "Something went wrong. Try again."
    }
}

/** The "Sign in again" screen's line: why the sign-in ended, for [email]. */
internal fun signInAgainText(email: String, unlinked: Boolean): String = if (unlinked) {
    // signing in again finds the device gone and wipes this phone (back to Welcome; the code is needed): said first
    "This phone was removed from your account on another device, so your sign-in${if (email.isNotBlank()) " for $email" else ""} ended. " +
        "Signing in again starts this phone fresh: what's on it now is cleared, and you'll need your recovery code. " +
        "What you synced comes back once you're in."
} else {
    // no promise about the data: the phone may have been removed elsewhere without this app knowing
    "Your sign-in${if (email.isNotBlank()) " for $email" else ""} ended. Sign in again in your browser."
}
