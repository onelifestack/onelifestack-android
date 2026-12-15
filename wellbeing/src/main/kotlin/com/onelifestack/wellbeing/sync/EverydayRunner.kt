package com.onelifestack.wellbeing.sync

import com.onelifestack.wellbeing.ui.Device
import com.onelifestack.core.net.ApiError
import com.onelifestack.wellbeing.usage.LocalStore
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.time.ZoneId

/**
 * Everyday sync as the app runs it: Settings turns it on or off, the 15-minute job and "sync soon" run a round. Pure
 * over its pieces, so the JVM tests drive it with the in-memory server. One thing at a time in this process ([mutex]):
 * a round never starts half-way through turning sync on (the choice is on before the phone has a device), and a
 * round's follow-up (registering again) runs before the next round.
 *
 * Turning on, in this order: the person's choice on (kv `everyday.sync`), then [Everyday.ensureDevice] (register and
 * re-key; it only switches the server on for a new id), then [Everyday.setSync] on (the server's switch), then one
 * round (the history goes up). Any step failing (or stopped) puts the choice back to off, so the phone never looks
 * synced when it isn't, and, once the server's switch was on, that switch back off as far as it can be reached. Every
 * server call here is bounded ([Everyday.TIMEOUT_MS]).
 *
 * A round that finds the phone removed from the account ([RoundResult.unlinked]) registers again here, after the
 * round, since [Everyday.lock] is not reentrant: the rows and the outbox move to the new id and, the old device gone,
 * the choice is off ([Everyday.ensureDevice]); Settings then says so ([REMOVED]) until sync is turned on again.
 *
 * A 401 `device_unlinked` from any of it (the API's answer, or the account's refresh refused for that reason) means
 * this phone was unlinked from the account on another device or browser: its everyday data is erased, sync is off and
 * Settings says so once ([UNLINKED], [Everyday.eraseUnlinked]). Any other 401 only means "sign in again".
 */
class EverydayRunner(
    private val store: () -> LocalStore,
    private val api: EverydayApi,
    private val deviceName: () -> String,
    private val now: () -> Long = System::currentTimeMillis,
    private val phoneZone: () -> ZoneId = ZoneId::systemDefault,
    /** This phone's presence for each round's ping (the tracker and the screen); null: none. */
    private val ping: suspend () -> Ping? = { null },
    private val timeoutMs: Long = Everyday.TIMEOUT_MS,
    /**
     * After an unlinked erase: this app's own sign-in is dropped too (the web forgets it), so Settings offers Sign in
     * rather than a switch that would only be refused again. Given the token the refused call sent
     * ([ApiError.refusedBearer]; null if none is known).
     */
    private val forgetSignIn: suspend (refused: String?) -> Unit = {},
    /**
     * After an erase or a delete that went through (an unlinked erase that erased, Delete everything, the on-phone
     * delete): the reminders went with it, so the app clears their notifications and sets the reminder alarm again
     * (#40 item 5). Errors are ignored: the data is gone either way.
     */
    private val erased: suspend () -> Unit = {},
) {
    private val mutex = Mutex()

    /**
     * Turns sync on (after the privacy copy was confirmed). Throws the failing step's error, the choice back off.
     *
     * A 401 `device_unlinked` here erases only a phone that had synced before ([Everyday.everSynced], read before the
     * choice is set on): a phone that never synced keeps all its local history, sync stays off, and only the sign-in
     * is dropped, so Settings offers Sign in again (the unlinked sign-in can't add a device anyway).
     */
    suspend fun turnOn() = mutex.withLock {
        val db = store()
        val synced = db.tx {
            Everyday.everSynced(db).also {
                db.setKv(Everyday.SYNC, "on")
                db.deleteKv(Everyday.NOTICE)
            }
        }
        var switchedOn: String? = null
        try {
            val id = Everyday.ensureDevice(db, api, deviceName(), now, phoneZone(), timeoutMs)
            Everyday.bounded(timeoutMs) { Everyday.setSync(db, api, id, true) }
            switchedOn = id
            roundLocked(db, id)
        } catch (e: Throwable) { // a failure, a timeout, or the screen gone: sync stays off
            if (Everyday.isUnlinked(e)) {
                // sync off either way; the server no longer knows this phone, so no switch to set
                if (synced) erase(db, e) else keepLocal(db, e)
                throw e
            }
            db.tx { db.setKv(Everyday.SYNC, "off") }
            // the server's switch back off too, as far as it can be reached, so it matches the phone's choice
            switchedOn?.let { id -> withContext(NonCancellable) { serverOff(id, erases = synced) } }
            throw e
        }
    }

    /**
     * The server's switch off, bounded; a failure is left for the next turn-on or turn-off. [erases]: a
     * `device_unlinked` answer erases this phone's everyday data (false: only for a phone that never synced before).
     */
    private suspend fun serverOff(id: String, erases: Boolean = true) {
        try {
            Everyday.bounded(timeoutMs) { api.setSync(id, false) }
        } catch (e: ApiError) {
            // off here whatever the server says: a paused phone sends nothing; unlinked elsewhere: erased too
            if (Everyday.isUnlinked(e)) {
                if (erases) erase(store(), e) else keepLocal(store(), e)
            }
        }
    }

    /** Unlinked while turning on a phone that never synced: its history stays, sync is off, the sign-in goes. */
    private suspend fun keepLocal(db: LocalStore, cause: Throwable) = withContext(NonCancellable) {
        db.tx { db.setKv(Everyday.SYNC, "off") }
        forget(cause)
    }

    /** This phone was unlinked elsewhere (401 `device_unlinked`): its everyday data goes, even if the caller left. */
    private suspend fun erase(db: LocalStore, cause: Throwable) = withContext(NonCancellable) {
        val gone = Everyday.eraseUnlinked(db, zoneName())
        forget(cause)
        if (gone) tellErased()
    }

    private suspend fun tellErased() {
        try {
            erased()
        } catch (e: Exception) {
            // the reminder check runs again on the next job anyway
        }
    }

    /** This phone's zone, for an erase that finds none stored; null if it can't be read. */
    private fun zoneName(): String? = runCatching { phoneZone().id }.getOrNull()

    /** [unlinked]: the 401 `device_unlinked` that ended the sign-in; its call's token goes along. */
    private suspend fun forget(unlinked: Throwable) {
        try {
            forgetSignIn((unlinked as? ApiError)?.refusedBearer)
        } catch (e: Exception) {
            // the data is gone either way; the sign-in ends on its next refusal
        }
    }

    /** [block], erasing this phone's everyday data first when the server says it was unlinked elsewhere. */
    private suspend fun <T> unlinkedErases(db: LocalStore, block: suspend () -> T): T = try {
        block()
    } catch (e: ApiError) {
        if (Everyday.isUnlinked(e)) erase(db, e)
        throw e
    }

    /**
     * Settings' "Delete everything" (after its confirm): [Everyday.deleteEverything] on the server, then here. Signed in
     * only; works with sync on or off (the server may hold this phone's data from before). Throws the server's error,
     * nothing deleted here then; unlinked elsewhere, this phone's data is erased anyway (and the error thrown). Not
     * cancellable (bounded instead): once the server may have deleted, leaving Settings must not skip the local clear.
     */
    suspend fun deleteEverything() = withContext(NonCancellable) {
        mutex.withLock {
            val db = store()
            unlinkedErases(db) { Everyday.bounded(timeoutMs) { Everyday.deleteEverything(db, api, now(), zoneName()) } }
            tellErased()
        }
    }

    /**
     * Signed out, Settings' "Delete all screen-time data on this phone" (after its confirm): this phone's everyday data
     * only ([Everyday.deleteLocal]); no call. Not cancellable, like [deleteEverything].
     */
    suspend fun deleteLocal() = withContext(NonCancellable) {
        mutex.withLock {
            Everyday.deleteLocal(store(), zoneName())
            tellErased()
        }
    }

    /**
     * Turns sync off: the choice first, at once (no round starts from now on; one already running finishes what it
     * started), then the server's switch once that round is done, as far as it can be reached (the next turn-on sets
     * it again anyway).
     */
    suspend fun turnOff() {
        val db = store()
        db.tx { db.setKv(Everyday.SYNC, "off") }
        mutex.withLock {
            val id = db.tx { db.kv(Everyday.DEVICE) } ?: return
            serverOff(id)
        }
    }

    /** One round (the job, "sync soon"); null before the phone has a device. Throws what the round throws. */
    suspend fun round(): RoundResult? = mutex.withLock {
        val db = store()
        val id = db.tx { db.kv(Everyday.DEVICE) } ?: return@withLock null
        unlinkedErases(db) { roundLocked(db, id) }
    }

    private suspend fun roundLocked(db: LocalStore, id: String): RoundResult {
        val r = EverydaySync(db, api, id, now, phoneZone, ping, timeoutMs).round()
        if (r.unlinked) {
            try {
                Everyday.ensureDevice(db, api, deviceName(), now, phoneZone(), timeoutMs)
            } finally {
                // the round only runs with the choice on: off now means the device was gone from the account
                db.tx { if (!Everyday.syncChoice(db)) db.setKv(Everyday.NOTICE, Everyday.NOTICE_REMOVED) }
            }
        }
        return r
    }

    companion object {
        val REMOVED get() = "This ${Device.word} was removed from your account. Sync is off; turn it on again."

        /**
         * Told once after this phone was unlinked from the account on another device or browser (401
         * `device_unlinked`): its everyday data was erased here (new wording, for the owner's review).
         */
        val UNLINKED get() = "This ${Device.word} was unlinked from your account on another device, so its screen time and reminders were erased here and sync is off. Sign in again to turn sync back on."
    }
}
