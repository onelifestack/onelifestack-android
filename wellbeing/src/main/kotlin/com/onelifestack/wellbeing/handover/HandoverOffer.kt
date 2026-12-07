package com.onelifestack.wellbeing.handover

/**
 * The handover card on Home (p2b Task 4, review #2). Before the import the person is asked ([Ask]): "Bring them
 * over" is the yes the import waits for. When the main app syncs this phone's screen time to the account and this
 * app's sync is off, the card says so and offers sync here (the same account, the shared sign-in), switched on by
 * default. After the yes and until the import is done, [Pending] says what it waits for. Done with sync declined (or a
 * turn-on that failed), Home keeps saying plainly that this phone's screen time no longer reaches the account until
 * sync is on here ([SyncGap]).
 */
sealed interface HandoverOffer {
    /** [askSync]: the main app syncs and this app doesn't: the sync switch shows, on. [mainSyncOn]: kept at the yes. */
    data class Ask(val askSync: Boolean, val mainSyncOn: Boolean) : HandoverOffer {
        val syncDefault get() = askSync
    }

    /**
     * Said yes (or imported again by itself), not done yet. [waitingForAccess]: this app can't count or remind yet
     * (Usage Access or notifications off), so the main app keeps both until then. [syncOffAhead]: the main app syncs and
     * this app doesn't: once moved, this phone's screen time won't reach the account until sync is on here.
     */
    data class Pending(val waitingForAccess: Boolean, val syncOffAhead: Boolean) : HandoverOffer

    data object SyncGap : HandoverOffer

    companion object {
        /**
         * [agreed]: the person said yes here. [done]: the import is stored. [mainSynced]: the main app's sync was on at
         * the yes or the import. [ready]: this app can count and remind. [lookup]: the main app's answer (null when not
         * asked: after the yes nothing is asked).
         */
        fun of(
            agreed: Boolean,
            done: Boolean,
            mainSynced: Boolean,
            wellbeingSyncOn: Boolean,
            ready: Boolean,
            lookup: MainApp.Lookup?,
        ): HandoverOffer? {
            if (done) return if (mainSynced && !wellbeingSyncOn) SyncGap else null
            if (agreed) return Pending(waitingForAccess = !ready, syncOffAhead = mainSynced && !wellbeingSyncOn)
            val s = (lookup as? MainApp.Lookup.Answered)?.state ?: return null
            // handed over before (this app's data cleared): it imports again by itself, nothing to ask
            if (s.handedOver) return Pending(waitingForAccess = !ready, syncOffAhead = s.syncOn && !wellbeingSyncOn)
            if (!s.hasData) return null
            return Ask(askSync = s.syncOn && !wellbeingSyncOn, mainSyncOn = s.syncOn)
        }
    }
}
