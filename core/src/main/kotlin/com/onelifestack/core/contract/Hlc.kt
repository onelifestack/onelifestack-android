package com.onelifestack.core.contract

/** Hybrid logical clock: `<ms, 13 digits>-<counter, 4 digits>-<deviceId>`; never goes backwards. */
object Hlc {
    fun now(prev: String?, deviceId: String, nowMs: Long): String {
        var ms = nowMs
        var counter = 0
        val p = prev?.let(::parse)
        if (p != null && p.first >= nowMs) {
            ms = p.first
            counter = p.second + 1
            if (counter > 9999) { // counter full: carry into the next millisecond
                ms += 1
                counter = 0
            }
        }
        return "${ms.toString().padStart(13, '0')}-${counter.toString().padStart(4, '0')}-$deviceId"
    }

    /** Compare as plain strings. */
    fun compare(a: String, b: String) = a.compareTo(b)

    /** Null (treated as no prev) unless [h] is 13 ASCII digits, '-', 4 ASCII digits, '-', then the device id. */
    private fun parse(h: String): Pair<Long, Int>? {
        if (h.length < 19 || h[13] != '-' || h[18] != '-') return null
        val ms = h.substring(0, 13)
        val counter = h.substring(14, 18)
        if (!ms.all { it in '0'..'9' } || !counter.all { it in '0'..'9' }) return null
        return ms.toLong() to counter.toInt()
    }
}
