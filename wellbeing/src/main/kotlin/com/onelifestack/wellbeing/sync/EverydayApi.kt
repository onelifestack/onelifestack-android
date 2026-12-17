package com.onelifestack.wellbeing.sync

import com.onelifestack.core.contract.Change

/**
 * What everyday sync needs from the account's server (plan p2a): the device list, the account's plain change log and
 * plain presence. No keys, no sealing: the server keeps changes as sent and every reader applies the merge rules.
 * Every failure is a [com.onelifestack.core.net.ApiError] (`status`, `code`); status 0 is no answer at all.
 * The engine only sees this interface, so the tests use an in-memory server.
 */
interface EverydayApi {
    /** `GET /api/devices`: the account's devices; `current` marks this sign-in's. */
    suspend fun devices(): List<DeviceView>

    /**
     * `POST /api/devices {name, kind:"android", everyday:true}`: a keyless everyday device for this sign-in. 409
     * `already_registered` when this sign-in already has one (a token borrowed from the main app).
     */
    suspend fun register(name: String): DeviceView

    /** `PATCH /api/devices/{id} {sync}`: the device's sync switch. */
    suspend fun setSync(id: String, on: Boolean): DeviceView

    /**
     * `POST /api/everyday/changes {deviceId, changes}`: 1–500 changes, at most 900 KiB; one bad change refuses the
     * whole batch (400). 404 when [deviceId] is unknown or unlinked, 409 `sync_paused` while its sync is off.
     * Changes already in the log, or stamped below the wipe point, count as skipped.
     */
    suspend fun push(deviceId: String, changes: List<Change>): PushResult

    /** `GET /api/everyday/changes?after=<seq>&limit=500`: the log after [after], oldest first. */
    suspend fun pull(after: Long): EverydayPage

    /** `DELETE /api/everyday`: deletes the account's everyday data on the server; answers the new wipe point. */
    suspend fun deleteAll(): String

    /**
     * `PUT /api/everyday/presence`: this device's plain ping (epoch ms between 2000-01-01 and now + 366 days; [fired]
     * at most 512 characters). 409 `sync_paused` while its sync is off, 404 for a device not on the account.
     */
    suspend fun putPresence(deviceId: String, usageUntil: Long?, inUseSince: Long?, fired: String? = null)

    /** `GET /api/everyday/presence`: the fresh pings of the account's devices (this one's too). */
    suspend fun presence(): List<PresenceView>

    /**
     * `GET /api/family/summary`: whether this account can use Family (the page the Settings row opens). False for
     * anything else: signed out, no answer, an error or an answer this app can't read. Blocks while it waits for the
     * server, so never call it on the main thread.
     */
    fun familyAvailable(): Boolean
}

/** A device of the account as `GET /api/devices` lists it (the fields everyday sync reads). */
data class DeviceView(
    val id: String,
    val name: String,
    val kind: String,
    val sync: Boolean,
    val current: Boolean,
    val live: Boolean = true,
    val lastSeenAt: String? = null,
)

data class PushResult(val accepted: Int, val skipped: Int)

/** One change of the account log: [seq] orders the log (the pull cursor), [deviceId] is who pushed it. */
data class EverydayItem(val seq: Long, val deviceId: String, val change: Change)

/** A page of the log. [wipedAt]: the server HLC (`<ms>-<counter>-server`) of the last "delete everything", or null. */
data class EverydayPage(val items: List<EverydayItem>, val more: Boolean, val wipedAt: String?)

/** A device's plain ping: [usageUntil] its last input while in use, null when idle; [at] when the server got it. */
data class PresenceView(val deviceId: String, val usageUntil: Long?, val inUseSince: Long?, val fired: String?, val at: Long)
