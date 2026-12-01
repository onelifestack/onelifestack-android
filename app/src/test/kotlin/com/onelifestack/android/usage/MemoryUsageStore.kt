package com.onelifestack.android.usage

/** [UsageStore] in memory, with the same all-or-nothing and version rules as the Room one. */
class MemoryUsageStore : UsageStore {
    var st: TrackerState? = null
    val sessionRows = LinkedHashMap<String, SessionRow>()
    val hours = LinkedHashMap<Triple<String, String, Long>, Int>()
    val pickupRows = LinkedHashMap<String, Int>()
    val appRows = LinkedHashMap<String, AppMeta>()
    var applies = 0

    /** Runs inside [apply] after the version check, before anything is stored (a second reader in between). */
    var beforeApply: (() -> Unit)? = null

    override fun state() = st

    @Synchronized
    override fun apply(expectedVersion: Long?, batch: Batch): Boolean {
        beforeApply?.let { beforeApply = null; it() }
        if (st?.version != expectedVersion) return false
        applies++
        for (s in batch.sessions) sessionRows.putIfAbsent(s.id, s)
        for ((k, v) in batch.hours) hours[k] = minOf(3600, (hours[k] ?: 0) + v)
        for ((d, n) in batch.pickups) pickupRows[d] = (pickupRows[d] ?: 0) + n
        for (a in batch.apps) appRows.putIfAbsent(a.appId, a)
        sessionRows.values.removeAll { it.end < batch.dropSessionsBefore }
        st = batch.state
        return true
    }

    @Synchronized
    override fun setTracking(t: Tracking, initial: TrackerState) {
        val cur = st ?: initial
        st = cur.copy(version = cur.version + 1, tracking = t)
    }

    override fun sessions(from: Long, to: Long) = sessionRows.values.filter { it.end > from && it.start < to }

    override fun pickups(day: String) = pickupRows[day]

    override fun apps() = appRows

    fun secondsOf(app: String) = hours.filterKeys { it.second == app }.values.sum()
}
