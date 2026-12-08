package com.onelifestack.android.sync

import com.onelifestack.android.account.Secrets
import com.onelifestack.android.account.StoredAccount
import com.onelifestack.core.contract.DataKey
import com.onelifestack.core.contract.Envelope
import com.onelifestack.core.net.ApiError
import com.onelifestack.android.net.ServerApi
import com.onelifestack.android.usage.LocalStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.Instant
import java.time.ZoneId

/** [Transport] over the app's [ServerApi] with this device's bearer token. */
class ApiTransport(private val api: ServerApi, private val token: String) : Transport {
    override suspend fun listDevices() = api.listDevices(token)
    override suspend fun sendBatch(env: Envelope, to: List<String>?) = api.sendBatch(token, env, to)
    override suspend fun fetchBatches(after: Long) = api.fetchBatches(token, after)
    override suspend fun ack(upTo: Long) = api.ack(token, upTo)
}

/**
 * One sync round for this phone, as the app and the 15-minute job run it (no FCM in the MVP: on app open, on the
 * job, and after local changes). Pure over its pieces, so the tests drive it with the fake relay:
 * - nothing without an account, a device id, keys and a token, or while onboarding runs ([Outcome.NotReady]);
 * - first this device's own `device_meta` (kind android, tracking, `usageUntil` = the last fully processed read,
 *   pickups of the last 30 days) and any reminder fields kept before it had a device id;
 * - the person's sync choice from onboarding, once, as `PATCH /api/devices/{id}` `{sync}`;
 * - then [SyncEngine.round]. Not listed any more → [Outcome.Unlinked] after [wipe] (local data and Keystore entries);
 *   401 → [Outcome.SignedOut] (the root stays; signing in again re-binds, or finds the device gone and wipes then).
 */
class SyncRunner(
    private val secrets: Secrets,
    private val api: ServerApi,
    private val store: () -> LocalStore,
    private val now: () -> Long,
    private val zone: () -> String,
    /** The name this phone goes by (onboarding's, or the default). */
    private val deviceName: () -> String,
    /** False while onboarding runs: nothing is sent or pulled before the person has answered the sync step. */
    private val onboarded: () -> Boolean = { true },
    /** Onboarding's sync choice not yet sent: true/false, or null when none waits. */
    private val pendingChoice: () -> Boolean? = { null },
    private val choiceSent: () -> Unit = {},
    /** The account left this phone: delete the database and every Keystore-wrapped secret. */
    private val wipe: suspend () -> Unit,
    private val log: (String, Throwable?) -> Unit = { _, _ -> },
    private val transport: (String) -> Transport = { token -> ApiTransport(api, token) },
    /**
     * A call answered 401 `device_unlinked` (this phone was unlinked elsewhere): the token holder ends that sign-in by
     * the refused token and keeps the reason, so "Sign in again" says why. Nothing is wiped for it here.
     */
    private val unlinked: suspend (refused: String) -> Unit = {},
) {
    sealed interface Outcome {
        data class Done(val result: RoundResult) : Outcome
        data object Paused : Outcome
        data object NotReady : Outcome
        data object Unlinked : Outcome
        data object SignedOut : Outcome
    }

    /** One round at a time in this process (the app and the job share the runner). */
    private val mutex = Mutex()

    suspend fun round(): Outcome = mutex.withLock { run() }

    private suspend fun run(): Outcome {
        val acc = StoredAccount.load(secrets) ?: return Outcome.NotReady
        val token = acc.token ?: return Outcome.SignedOut
        val self = acc.deviceId ?: return Outcome.NotReady
        val keys = acc.keys ?: return Outcome.NotReady
        if (!onboarded()) return Outcome.NotReady
        val db = store()
        val t = now()
        db.tx {
            Own.stampPending(db, self, t)
            // nothing read yet (the reader always runs first, so rare): no device_meta until there is a state to tell
            val st = db.tracker() ?: return@tx
            val from = Instant.ofEpochMilli(t - PICKUP_DAYS * DAY).atZone(ZoneId.of(zone())).toLocalDate().toString()
            val pickups = db.pickupsFrom(from).mapValues { it.value.toLong() }.takeIf { it.isNotEmpty() }
            Own.deviceMeta(db, self, deviceName(), st.tracking.wire, st.readUntil, pickups, t)
        }
        try {
            pendingChoice()?.let { on ->
                api.setSync(token, self, on)
                choiceSent()
            }
            val r = SyncEngine(db, transport(token), DataKey.derive(acc.root), self, keys, now, { log(it, null) }).round()
            return when {
                r.unlinked -> {
                    wipe()
                    Outcome.Unlinked
                }
                r.paused -> Outcome.Paused
                else -> Outcome.Done(r)
            }
        } catch (e: ApiError) {
            if (e.status == 401) {
                // unlinked elsewhere: the holder ends this sign-in and keeps why (PR #43 review); errors leave a plain 401
                if (e.code == ApiError.DEVICE_UNLINKED) {
                    try {
                        unlinked(e.refusedBearer ?: token)
                    } catch (c: kotlinx.coroutines.CancellationException) {
                        throw c
                    } catch (x: Exception) {
                        log("unlink reason not kept", x)
                    }
                }
                return Outcome.SignedOut
            }
            if (e.status == 404 && e.code == "not_found" && isGone(token, self)) {
                wipe()
                return Outcome.Unlinked
            }
            throw e
        }
    }

    /**
     * A 404 for this device's own row (the pause PATCH): unlinked only if the list agrees. A failed list is "not
     * gone"; a cancel is passed on (never read as an answer).
     */
    private suspend fun isGone(token: String, self: String): Boolean =
        try {
            api.listDevices(token).none { it.id == self }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            false
        }

    companion object {
        const val PICKUP_DAYS = 30L
        private const val DAY = 24 * 60 * 60 * 1000L
    }
}
