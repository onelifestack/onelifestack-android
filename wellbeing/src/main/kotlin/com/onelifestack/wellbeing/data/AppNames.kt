package com.onelifestack.wellbeing.data

/**
 * This app's own name in the list of apps. A name is stored once, when an app is first seen, and comes from the other
 * devices too, so anyone who used a beta before the rename (19 Dec 2026) has the old one. It is put right when read; the
 * stored and synced records stay as they are.
 */
object AppNames {
    /** Up to beta 7 and Windows 0.3.0. In two pieces, so that a search and replace of the name leaves it alone. */
    const val OLD = "My Digital " + "Well" + " Being"

    fun current(stored: String): String = if (stored == OLD) "My Digital Wellbeing" else stored
}
