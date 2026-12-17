package com.onelifestack.wellbeing.ui

/** Settings' Family row: where it goes, and what is said when nothing on the phone can open it. */
object Family {
    const val TITLE = "Family"

    /** The Family page on the server this build talks to ([base] is its address; the debug build's differs). */
    fun link(base: String): String = base.trimEnd('/') + "/family"

    val NO_BROWSER get() = "There's no browser on this ${Device.word} to open Family with."
}
