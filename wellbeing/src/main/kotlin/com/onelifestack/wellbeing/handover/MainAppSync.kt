package com.onelifestack.wellbeing.handover

import com.onelifestack.wellbeing.usage.LocalStore

/**
 * This app's sync was just turned on or off: a main app already told of the handover ([MainAppReminders.told]) hears it
 * at once ([MainApp.syncChanged]), so its "no longer reaches your account" block follows the switch instead of waiting
 * for the next reminder check's ask (~15 min). Before the handover nothing is said: the import says it. A main app
 * that can't be reached is left to the next ask, which carries the same value.
 */
class MainAppSync(
    private val store: () -> LocalStore,
    private val main: MainApp,
    private val syncOn: () -> Boolean,
    private val log: (String, Throwable?) -> Unit = { _, _ -> },
) {
    /** Blocking (a cross-process call): off the main thread. Never throws. */
    fun tell() {
        try {
            if (!MainAppReminders.told(store())) return
            main.syncChanged(syncOn())
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            log("main app not told of the sync change", e)
        }
    }
}
