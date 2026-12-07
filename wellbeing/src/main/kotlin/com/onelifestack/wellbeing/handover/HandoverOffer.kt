package com.onelifestack.wellbeing.handover

/**
 * The handover card on Home (p2b Task 4, review #2). Before the import the person is asked ([Ask]): "Bring them
 * over" is the yes the import waits for. When the main app syncs this phone's screen time to the account and this
 * app's sync is off, the card says so and offers sync here (the same account, the shared sign-in), switched on by
 * default. Declined (or a turn-on that failed), Home keeps saying plainly that this phone's screen time no longer
 * reaches the account until sync is on here ([SyncGap]).
 */
sealed interface HandoverOffer {
    /** [askSync]: the main app syncs and this app doesn't: the sync switch shows, on. [mainSyncOn]: kept at the yes. */
    data class Ask(val askSync: Boolean, val mainSyncOn: Boolean) : HandoverOffer {
        val syncDefault get() = askSync
    }

    data object SyncGap : HandoverOffer

    companion object {
        /**
         * [agreed]: the person said yes here, or the import is done. [mainSynced]: the main app's sync was on at the
         * yes or the import. [lookup]: the main app's answer (null when not asked: after the yes nothing is asked).
         */
        fun of(agreed: Boolean, mainSynced: Boolean, wellbeingSyncOn: Boolean, lookup: MainApp.Lookup?): HandoverOffer? {
            val gap = if (wellbeingSyncOn) null else SyncGap
            if (agreed) return if (mainSynced) gap else null
            val s = (lookup as? MainApp.Lookup.Answered)?.state ?: return null
            // handed over before (this app's data cleared): it imports again by itself, nothing to ask
            if (s.handedOver) return if (s.syncOn) gap else null
            if (!s.hasData) return null
            return Ask(askSync = s.syncOn && !wellbeingSyncOn, mainSyncOn = s.syncOn)
        }
    }
}
