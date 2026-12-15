package com.onelifestack.wellbeing.ui

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Settings' Appearance: Light, Dark, or Same as phone (the phone's own night mode decides). */
enum class ThemeMode(private val fixed: String?, val key: String) {
    LIGHT("Light", "light"),
    DARK("Dark", "dark"),
    SYSTEM(null, "system");

    val label: String get() = fixed ?: "Same as ${Device.word}"

    companion object {
        fun of(key: String?) = entries.firstOrNull { it.key == key }
    }
}

/**
 * Light by default (owner, 13 Dec 2026): the phone's own dark setting is read only when the person picks "Same as
 * phone". The choice is kept here so a cold start doesn't flash the other theme. [dark] is true only for an explicit
 * Dark (what the account reports as "dark"); whether the screen is dark is [isDark].
 */
object ThemeChoice {
    private const val FILE = "ols_theme"
    private const val KEY = "dark"
    private const val MODE_KEY = "mode"
    private val state = MutableStateFlow(false)
    private val modeState = MutableStateFlow(ThemeMode.LIGHT)
    val dark: StateFlow<Boolean> get() = state
    val mode: StateFlow<ThemeMode> get() = modeState

    private fun prefs(c: Context): SharedPreferences = c.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    /** Reads the kept choice (absent = light). Cheap; call before the first frame. Returns [dark]. */
    fun load(c: Context): Boolean {
        val p = prefs(c)
        val m = ThemeMode.of(p.getString(MODE_KEY, null)) ?: if (p.getBoolean(KEY, false)) ThemeMode.DARK else ThemeMode.LIGHT
        modeState.value = m
        state.value = m == ThemeMode.DARK
        return state.value
    }

    /** Records an explicit Dark (true) or Light (false). */
    fun set(c: Context, dark: Boolean) = setMode(c, if (dark) ThemeMode.DARK else ThemeMode.LIGHT)

    fun setMode(c: Context, mode: ThemeMode) {
        modeState.value = mode
        state.value = mode == ThemeMode.DARK
        prefs(c).edit().putString(MODE_KEY, mode.key).putBoolean(KEY, mode == ThemeMode.DARK).apply()
    }

    /** Dark on screen: chosen, or "Same as phone" with the phone in night mode. */
    fun isDark(mode: ThemeMode, systemDark: Boolean): Boolean = mode == ThemeMode.DARK || (mode == ThemeMode.SYSTEM && systemDark)
}
