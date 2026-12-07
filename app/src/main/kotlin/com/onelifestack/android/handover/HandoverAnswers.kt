package com.onelifestack.android.handover

import com.onelifestack.android.usage.LocalStore
import com.onelifestack.core.handover.Handover

/**
 * What [HandoverProvider] answers My Digital Well Being from (p2b Task 4), over this app's pieces. Pure: the JVM tests
 * drive it with a memory store. [self]: this phone's device id while an account is here (null: nothing to hand over,
 * no database opened). [mark]: the wellbeing app imported; this app stops counting and reminding.
 */
class HandoverAnswers(
    private val handedOver: () -> Boolean,
    private val self: () -> String?,
    private val onboarded: () -> Boolean,
    private val store: () -> LocalStore,
    private val mark: () -> Unit,
) : HandoverProvider.Source {
    override fun state(): Handover.State {
        val handed = handedOver()
        val me = self()
        if (me == null) return Handover.State(remindersOn = false, reminderIds = emptySet(), hasData = false, handedOver = handed)
        // handed over: asked on every wellbeing check, so answered without opening the database. The rows handed over
        // are still here (the handover needed some, and this app deletes none of them), so a wellbeing app that lost
        // its own (data cleared, reinstalled) sees there is something to import again (review #5)
        if (handed) return Handover.State(remindersOn = false, reminderIds = emptySet(), hasData = true, handedOver = true)
        val db = store()
        // the rule remindersNow and ReminderRunner.tick keep: shown here once onboarded, until handed over
        val on = onboarded()
        return Handover.State(
            remindersOn = on,
            reminderIds = if (on) HandoverExport.shownReminderIds(db) else emptySet(),
            hasData = HandoverExport.hasData(db, me),
            handedOver = false,
        )
    }

    override fun page(kind: Handover.Kind, after: String?): String {
        val me = self() ?: return Handover.pageJson(emptyList(), null)
        return HandoverExport.page(store(), me, kind, after)
    }

    override fun imported() = mark()
}
