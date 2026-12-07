package com.onelifestack.wellbeing.handover

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Where [ImportFromMainApp] runs (review #6): never on Home's refresh, only on the background job ([runNow]) and once in
 * the background right after the person says yes ([start]). One at a time: a run asked for while one is under way
 * returns at once instead of waiting behind it. The import has its own overall deadline
 * ([ImportFromMainApp.DEADLINE_MS]).
 */
class MainAppImport(
    /** A new import over the current store; null while there's nothing to run (not onboarded). */
    private val importer: () -> ImportFromMainApp?,
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    /** Each run's result (re-arm reminders and plan a sync round after an import). */
    private val done: (ImportFromMainApp.Result) -> Unit = {},
    private val log: (String, Throwable?) -> Unit = { _, _ -> },
) {
    private val running = AtomicBoolean(false)

    /** One import now, unless one is running (null then, at once). */
    suspend fun runNow(): ImportFromMainApp.Result? {
        if (!running.compareAndSet(false, true)) return null
        try {
            val r = withContext(io) { importer()?.run() } ?: return null
            done(r)
            return r
        } finally {
            running.set(false)
        }
    }

    /** Starts one import in the background and returns at once; a failure is logged (the job tries again). */
    fun start(): Job = scope.launch {
        try {
            runNow()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log("import from the main app failed", e)
        }
    }
}
