package com.onelifestack.wellbeing.data

import android.content.Context
import com.onelifestack.wellbeing.ui.AppController

/**
 * The one-time "Your history on this phone was reset" flag: plain prefs (it holds nothing private), kept apart from the
 * Keystore-wrapped store whose loss it reports, so it survives that store being cleared. Not backed up
 * (data_extraction_rules.xml excludes every file).
 */
class HistoryReset(context: Context) : AppController.Notice {
    private val prefs = context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    fun mark() {
        prefs.edit().putBoolean(KEY, true).commit()
    }

    override fun pending() = prefs.getBoolean(KEY, false)

    override fun seen() {
        prefs.edit().remove(KEY).apply()
    }

    private companion object {
        const val FILE = "wellbeing_notices"
        const val KEY = "history_reset"
    }
}
