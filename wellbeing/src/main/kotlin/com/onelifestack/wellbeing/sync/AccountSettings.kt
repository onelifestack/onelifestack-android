package com.onelifestack.wellbeing.sync

import com.onelifestack.core.sync.FieldTable
import com.onelifestack.core.sync.SyncDb
import com.onelifestack.core.contract.JsonObject
import com.onelifestack.core.contract.JsonString
import com.onelifestack.core.contract.JsonValue
import com.onelifestack.wellbeing.reminders.QuietHours
import java.time.ZoneId

/**
 * The account's synced `settings` record (RECORDS.md; the web's `SyncedSettings`). Defaults as the web's
 * `DEFAULT_SETTINGS`: no quiet hours, time zone "UTC", no display name, so every device names the same slots.
 * [timezoneSet]: the record has a time zone (else the default is in use and the phone offers its own).
 */
data class AccountSettings(
    val quietHours: QuietHours = QuietHours(),
    val timezone: String = DEFAULT_ZONE,
    val displayName: String = "",
    val timezoneSet: Boolean = false,
) {
    companion object {
        const val DEFAULT_ZONE = "UTC"

        fun read(db: SyncDb): AccountSettings {
            val f = db.fields(FieldTable.SETTINGS, Own.SETTINGS_ID).orEmpty()
            val q = f["quietHours"]?.v as? JsonObject
            // a zone this phone doesn't know is read as the default rather than crashing every reminder check
            val tz = (f["timezone"]?.v as? JsonString)?.value?.takeIf { z -> runCatching { ZoneId.of(z) }.isSuccess }
            return AccountSettings(
                quietHours = QuietHours((q?.get("from") as? JsonString)?.value, (q?.get("to") as? JsonString)?.value),
                timezone = tz ?: DEFAULT_ZONE,
                displayName = (f["displayName"]?.v as? JsonString)?.value ?: "",
                timezoneSet = tz != null,
            )
        }

        /** `quietHours` as one whole value: `{}` for none, else both ends. */
        fun quietJson(q: QuietHours): JsonValue =
            if (q.from.isNullOrEmpty() || q.to.isNullOrEmpty()) JsonObject.of() else JsonObject.of("from" to JsonString(q.from), "to" to JsonString(q.to))

        /** "HH:MM", 00:00–23:59. */
        fun isTime(s: String) = Regex("([01]\\d|2[0-3]):[0-5]\\d").matches(s)
    }
}
