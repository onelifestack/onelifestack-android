package com.onelifestack.wellbeing.ui

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Light by default, dark only when chosen (owner, 13 Dec 2026): the phone's own dark setting is not read. The choice
 * is the last theme the account reported ("dark" or not), kept here so a cold start doesn't flash the other one.
 * Nothing has chosen dark yet, so it is light until [set] is called with true.
 */
object ThemeChoice {
    private const val FILE = "ols_theme"
    private const val KEY = "dark"
    private val state = MutableStateFlow(false)
    val dark: StateFlow<Boolean> get() = state

    private fun prefs(c: Context): SharedPreferences = c.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    /** Reads the kept choice (absent = light). Cheap; call before the first frame. */
    fun load(c: Context): Boolean = prefs(c).getBoolean(KEY, false).also { state.value = it }

    /** Records the theme the account uses; true only for an explicit dark. */
    fun set(c: Context, dark: Boolean) {
        state.value = dark
        prefs(c).edit().putBoolean(KEY, dark).apply()
    }
}
