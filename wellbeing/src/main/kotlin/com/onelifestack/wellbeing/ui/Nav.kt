package com.onelifestack.wellbeing.ui

import com.onelifestack.wellbeing.insights.DeviceStatus
import com.onelifestack.wellbeing.insights.Insights
import com.onelifestack.wellbeing.onboarding.Onboarding
import com.onelifestack.wellbeing.onboarding.Reminder
import com.onelifestack.wellbeing.reminders.QuietHours
import com.onelifestack.wellbeing.usage.Today

/** Every screen, as data (pure Kotlin: the rules are JVM-tested). The main app's, without the account screens. */
sealed interface Screen {
    data object Loading : Screen

    /**
     * [today]: this phone's screen time today, once read. [usageOff]: this app's Usage Access is off (never granted,
     * or revoked), so Home says so and offers it again instead of showing missing time as none.
     */
    data class Home(
        val today: Today? = null,
        val usageOff: Boolean = false,
        /** The last read of screen time failed: say so rather than wait forever. */
        val readFailed: Boolean = false,
        /** This phone's day, the next reminder and the done counts (null until read). */
        val summary: HomeSummary? = null,
        /** The handover card: bring OneLifeStack's screen time over, or the sync gap after it (null: none). */
        val handover: com.onelifestack.wellbeing.handover.HandoverOffer? = null,
        /** The card's sync switch (on by default when it shows). */
        val handoverSync: Boolean = true,
        val handoverBusy: Boolean = false,
        val handoverNote: String? = null,
        /** Signed out (after an unlink): the card's sync offer is Sign in, not "Turn sync on". */
        val handoverSignedOut: Boolean = false,
    ) : Screen

    /** Screen time: a day or a week; [device] filters to one. */
    data class Time(
        val date: String? = null,
        val week: Boolean = false,
        val device: String? = null,
        val view: TimeView? = null,
        val devices: List<DeviceStatus> = emptyList(),
        val error: String? = null,
    ) : Screen

    /** One app's week (from Screen time); [date] is the day or week Screen time was on. */
    data class AppDetail(val appId: String, val name: String, val date: String?, val week: Insights.AppWeek? = null, val error: String? = null) : Screen

    data class Reminders(
        val rows: List<ReminderRow>? = null,
        val addable: List<Reminder> = emptyList(),
        val error: String? = null,
        val note: String? = null,
        /** The zone the times are in: the one the reminder engine schedules in (null until read). */
        val timezone: String? = null,
        val timezoneSet: Boolean = false,
        /** "Next: Drink water at 19:00, in 26 minutes" (null: none read). */
        val next: String? = null,
        /** "Quiet from 22:00 to 07:00" (null: no quiet hours). */
        val quiet: String? = null,
    ) : Screen

    /**
     * The editor: [id] null for a new reminder; [start] the form as it opened for a reminder already kept (Save
     * writes only what changed since), null for a new one or a starter added.
     */
    data class EditReminder(
        val id: String?,
        val form: ReminderForm,
        val errors: Map<String, String> = emptyMap(),
        val busy: Boolean = false,
        val error: String? = null,
        val start: ReminderForm? = null,
    ) : Screen

    /**
     * Settings. [syncAsk]: the sync switch was tapped, so the privacy copy ([Everyday.PRIVACY]) shows with its
     * confirm; sync can only be turned on from there. [deleteAsk]: "Delete everything" was tapped, so what it deletes
     * ([Everyday.DELETE_ASK]) shows with its confirm.
     */
    data class Settings(
        val view: SettingsView? = null,
        val note: String? = null,
        val error: String? = null,
        val busy: Boolean = false,
        val syncAsk: Boolean = false,
        val deleteAsk: Boolean = false,
        /**
         * The server refused "Delete everything" as unlinked and nothing was erased, while the account still looks
         * signed in (the main app's token not yet refused): only the on-phone delete is offered, as when signed out.
         */
        val localDelete: Boolean = false,
    ) : Screen {
        /** The delete offered here works on this phone only ([Everyday.DELETE_LOCAL]). */
        /** Also while the account isn't known (null): a delete on the server can't run without the main app answering. */
        val deletesLocally: Boolean get() = view?.signedIn != true || localDelete
        /**
         * What "Sync & data" says: the privacy copy while it is asked, else on or off. Signed out with sync chosen
         * (the sign-in ended, e.g. this phone was removed elsewhere): nothing is sent until the person signs in again.
         */
        val syncText: String
            get() = when {
                view?.signedIn == false -> if (view?.syncOn == true) Everyday.SIGNED_OUT else Everyday.OFF
                syncAsk || view?.syncOn == true -> Everyday.PRIVACY
                else -> Everyday.OFF
            }
    }

    /**
     * One onboarding step; [note] e.g. "not on yet". [canGoBack]: every step after the first shows Back. [picked]:
     * the starters chosen before, kept when Back returns to that step (null: none chosen yet, so the defaults).
     */
    data class Onboard(
        val step: Onboarding.Step,
        val note: String? = null,
        val busy: Boolean = false,
        val canGoBack: Boolean = false,
        val picked: Set<String>? = null,
    ) : Screen {
        /** Every onboarding step ends with what sync would mean, and that it is off. */
        val foot: String get() = Everyday.FOOT
    }

    /** The tab a screen belongs to (the bottom bar marks it); null outside the tabs. */
    val tab: Tab?
        get() = when (this) {
            is Home -> Tab.HOME
            is Time, is AppDetail -> Tab.TIME
            is Reminders, is EditReminder -> Tab.REMINDERS
            is Settings -> Tab.SETTINGS
            else -> null
        }
}

/**
 * The privacy copy of everyday sync, verbatim from the brief (a test pins it). Never the old line that said the data
 * stays private on the device: with sync on, the server keeps this data.
 */
object Everyday {
    const val PRIVACY = "With sync on, your screen time and reminders are kept on our server, so your other devices can show them: which apps you used, when and for how long, on which device, and your reminders. We keep it for 13 months, then delete it. You can delete all of it at any time in Settings, under Data."
    const val OFF = "Sync is off: your screen time and reminders stay on this device, and nothing is sent to our server."
    const val FOOT = "Sync is off until you turn it on. With it on, we keep your screen time and reminders for 13 months."

    /** Signed out with sync chosen (new wording, for the owner's review). */
    /** Signed out with the main app holding the phone's sign-in: sign in there. */
    val SIGN_IN_IN_MAIN_APP get() = "Sign in to OneLifeStack on this ${Device.word}, then come back here to turn sync on."

    const val SIGNED_OUT = "You're signed out, so nothing is sent to our server. Sign in again to keep syncing."

    /** The main app holds the phone's sign-in but isn't answering now: neither signed in nor out (no Sign in offered). */
    const val ACCOUNT_UNKNOWN = "OneLifeStack isn't answering right now, so your sync settings can't be shown. They'll be back once it answers."

    /**
     * The button [PRIVACY] promises ("delete all of it at any time in Settings, under Data"): shown under Sync &
     * data whenever signed in, sync on or off. New wording below, for the owner's review.
     */
    const val DELETE = "Delete everything"
    val DELETE_ASK get() = "Delete all your screen time and reminders? This deletes the data of every device on your account, not only this ${Device.word}'s. They are deleted from our server and from this ${Device.word}, and your other devices delete them when they next sync. This can't be undone."
    const val DELETE_CONFIRM = "Delete it all"
    const val DELETE_KEEP = "Keep it"
    val DELETED get() = "Deleted. Your screen time and reminders are gone from our server and from this ${Device.word}."
    /** No answer, or a refusal: the server may not have deleted, and this phone kept everything. */
    val DELETE_FAILED get() = "Your screen time and reminders couldn't be deleted, so they're still on this ${Device.word}. Check your connection and try again."
    const val DELETE_SIGNED_OUT = "You're signed out, so nothing was deleted. Sign in again, then delete."

    /**
     * A delete answered "unlinked from the account" when this phone had nothing to erase (it never synced): nothing
     * was deleted anywhere, and the sign-in is gone (new wording, for the owner's review).
     */
    val DELETE_UNLINKED get() = "This ${Device.word} is no longer linked to your account, so nothing was deleted from our server. Your screen time and reminders are still on this ${Device.word}: delete them here below, or sign in again to delete them from our server too."

    /**
     * Signed out, the delete still offered (PR #31 review 4): this phone's copy only, and it says so (new wording, for
     * the owner's review).
     */
    val DELETE_LOCAL get() = "Delete all screen-time data on this ${Device.word}"
    val DELETE_LOCAL_ASK get() = "Delete the screen time, reminders and reminder settings (quiet hours, time zone) kept on this ${Device.word}? Only this ${Device.word}'s copy is deleted: nothing is deleted from our server. To delete it there too, sign in and use Delete everything. This can't be undone."
    val DELETED_LOCAL get() = "Deleted from this ${Device.word}. Nothing was deleted from our server."
    /** The on-phone delete makes no call: only this phone's database can have failed. */
    val DELETE_LOCAL_FAILED get() = "Your screen time and reminders couldn't be deleted from this ${Device.word}, so they're still here. Try again."
}

/**
 * What Settings shows (read off the main thread). [signedIn]: the phone's account (the main app's sign-in, or this
 * app's own); signed out, "Sync & data" offers Sign in instead of the switch; null: not known now (the main app holds
 * the sign-in but didn't answer), so neither the switch nor Sign in, only [Everyday.ACCOUNT_UNKNOWN]. [holder]: the main app holds the phone's
 * sign-in, so signing in happens there. [syncNote]: a notice kept for Settings
 * ([com.onelifestack.wellbeing.sync.EverydayRunner.REMOVED]).
 */
data class SettingsView(
    val timezone: String,
    val timezoneSet: Boolean,
    val phoneZone: String,
    val quiet: QuietHours,
    val syncOn: Boolean,
    val version: String,
    val signedIn: Boolean? = true,
    val holder: Boolean = false,
    val syncNote: String? = null,
    /** The signed-in account can use Family (the server said so): Settings offers the Family row. */
    val family: Boolean = false,
)

/**
 * The phone's account as Settings needs it: signed in or not (null: not known, the main app holds the sign-in but
 * didn't answer), and whether the main app holds the sign-in.
 */
data class AccountView(val signedIn: Boolean?, val holder: Boolean)

/** Durations as Home writes them. */
object TimeText {
    /** "1 pickup", "3 pickups"; a TV isn't picked up: "turned on once", "turned on 3 times". */
    fun pickups(n: Long): String = when {
        Device.tv -> if (n == 1L) "turned on once" else "turned on $n times"
        else -> "$n ${if (n == 1L) "pickup" else "pickups"}"
    }

    /** Short facts on one line, starting with a capital: "Turned on 3 times · longest stretch 48m". */
    fun facts(parts: List<String>): String = parts.joinToString(" · ").replaceFirstChar { it.uppercaseChar() }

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

        /** Show [screen] (the controller reloads a tab). */
        class To(val screen: Screen) : Back

        /** An onboarding step after the first: the step before it, with what was picked there. */
        data object PreviousStep : Back
    }

    fun back(s: Screen): Back = when (s) {
        // the tabs go back to Home; a screen inside a tab to its tab (the controller reloads it)
        is Screen.Time, is Screen.Reminders, is Screen.Settings -> Back.To(Screen.Home())
        is Screen.AppDetail -> Back.To(Screen.Time(date = s.date))
        is Screen.EditReminder -> if (s.busy) Back.Stay else Back.To(Screen.Reminders())
        // every step after the first goes back one step, entries kept; the first leaves the app
        is Screen.Onboard -> when {
            s.busy -> Back.Stay
            s.canGoBack -> Back.PreviousStep
            else -> Back.Exit
        }
        is Screen.Home, is Screen.Loading -> Back.Exit
    }
}
