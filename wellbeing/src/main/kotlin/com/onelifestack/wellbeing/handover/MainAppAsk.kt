package com.onelifestack.wellbeing.handover

import com.onelifestack.wellbeing.usage.LocalStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * One reminder check's question to the main app: which reminders does it still show here ([MainAppReminders])? It
 * waits at most [limitMs] (the main app's process may have to start). No answer in time, or any failure, is
 * [MainApp.Lookup.Unknown]: this app then shows its own (review #3: a rare duplicate is acceptable, silence is not).
 */
class MainAppAsk(
    private val store: () -> LocalStore,
    private val lookup: () -> MainApp.Lookup,
    /** Where the main app is asked (cross-process, may block): outside any check's own scope. */
    private val asking: CoroutineScope,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val limitMs: Long = LIMIT_MS,
    private val log: (String, Throwable?) -> Unit = { _, _ -> },
) {
    /** The main app's answer within [limitMs]; none in time is [MainApp.Lookup.Unknown]. Throws what the ask threw. */
    suspend fun lookupWithin(): MainApp.Lookup {
        // a binder call can't be cut short: it runs detached, and the caller stops waiting at the limit
        val asked = asking.async { lookup() }
        return withTimeoutOrNull(limitMs) { asked.await() } ?: MainApp.Lookup.Unknown.also { log("the main app didn't answer in time", null) }
    }

    suspend fun leftToMainApp(): (String) -> Boolean = try {
        val toldWhenAsked = withContext(io) { MainAppReminders.told(store()) }
        val answer = lookupWithin()
        withContext(io) {
            MainAppReminders.check(store(), answer, toldWhenAsked) { log("the main app forgot the handover: importing again", null) }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        log("the main app couldn't be asked: this app shows its reminders", e)
        MainAppReminders.leftTo(MainApp.Lookup.Unknown)
    }

    companion object {
        /** How long a reminder check waits for the main app's answer. */
        const val LIMIT_MS = 3_000L
    }
}
