package com.onelifestack.wellbeing.handover

import com.onelifestack.core.handover.Handover

/** The main app's provider as the wellbeing app sees it, in memory. */
class FakeMainApp : MainApp {
    /** False: not on the phone. */
    var installed = true

    /** True: installed but from before the handover (no provider): nothing can be asked of it. */
    var old = false
    var ackFails = false

    /** The main app is signed in with sync on. */
    var syncOn = false
    var told = 0

    /** What this app said of its sync through [syncChanged]. */
    val syncSaid = ArrayList<Boolean>()
    var syncFails = false
    var pageReads = 0
    val rows = HashMap<Handover.Kind, List<Handover.Row>>()

    /** What the main app's reminders do now: on (it shows them) until it was told the import is done. */
    val remindersOn get() = installed && told == 0

    override fun lookup(): MainApp.Lookup = when {
        !installed -> MainApp.Lookup.Absent
        old -> MainApp.Lookup.Unknown
        else -> MainApp.Lookup.Answered(state()!!)
    }

    fun state(): Handover.State? = if (!installed || old) null else Handover.State(
        remindersOn = remindersOn,
        reminderIds = if (remindersOn) (rows[Handover.Kind.REMINDERS].orEmpty().map { (it as Handover.Fields).id } + "starter-water").toSet() else emptySet(),
        hasData = rows.values.any { it.isNotEmpty() },
        handedOver = told > 0,
        syncOn = syncOn,
    )

    override fun page(kind: Handover.Kind, after: String?): Handover.Page {
        pageReads++
        val (list, next) = Handover.page(rows[kind].orEmpty(), after, 2)
        return Handover.Page(list, next)
    }

    /** Reinstalled, or its data cleared: it no longer knows it was handed over, and shows reminders again. */
    fun forget() {
        told = 0
    }

    override fun imported() {
        if (ackFails) throw IllegalStateException("main app gone mid-call")
        told++
    }

    override fun syncChanged(on: Boolean) {
        if (syncFails) throw IllegalStateException("main app gone mid-call")
        syncSaid += on
    }
}
