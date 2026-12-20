package com.onelifestack.wellbeing.ui

import android.app.Application
import android.Manifest
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import com.onelifestack.core.contract.JsonValue
import com.onelifestack.core.sync.AppRec
import com.onelifestack.core.sync.DeviceRec
import com.onelifestack.core.sync.EventRec
import com.onelifestack.core.sync.SessionRec
import com.onelifestack.core.sync.UsageHourRec
import com.onelifestack.wellbeing.BuildConfig
import com.onelifestack.wellbeing.MemorySecrets
import com.onelifestack.wellbeing.R
import com.onelifestack.wellbeing.insights.Ranges
import com.onelifestack.wellbeing.onboarding.MemoryReminders
import com.onelifestack.wellbeing.onboarding.Onboarding
import com.onelifestack.wellbeing.onboarding.Reminder
import com.onelifestack.wellbeing.onboarding.Starters
import com.onelifestack.wellbeing.reminders.QuietHours
import com.onelifestack.wellbeing.reminders.ReminderRunner
import com.onelifestack.wellbeing.sync.AccountSettings
import com.onelifestack.wellbeing.usage.AppToday
import com.onelifestack.wellbeing.usage.Today
import com.onelifestack.wellbeing.usage.Tracking
import java.io.File
import java.time.LocalDate
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.After
import org.junit.Assume
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The Google Play pictures: the app's real screens drawn with made-up data (plain app names, nobody's real time), and
 * the icon and feature graphic. To docs/store/screenshots/. Opt-in:
 *   SCREENSHOTS=1 ./gradlew :wellbeing:testDebugUnitTest --tests '*StoreScreenshotsTest*'
 * Phone 1080x2160 (Play allows 2:1 at most); tablets 9:16: 7 inch 1224x2176, 10 inch 1620x2880.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h720dp-xxhdpi")
class StoreScreenshotsTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val out = File("../docs/store/screenshots")

    private object Sample {
        const val TZ = "Asia/Kolkata"
        const val PHONE = "phone"
        const val LAPTOP = "laptop"
        private const val TODAY = "2026-12-17"
        val now = Ranges.localToUtc(TODAY, 18 * 60 + 40, TZ)
        val apps = listOf(
            AppRec("video", "Videos", "Video", null), AppRec("chat", "Messages", "Social", null), AppRec("read", "Reader", "Reading", null),
            AppRec("maps", "Maps", "Other", null), AppRec("docs", "Documents", "Work", null), AppRec("browser", "Browser", "Browsing", null),
            AppRec("mail", "Mail", "Work", null),
        )

        /** Minutes of each app per hour of a usual day. */
        private val phone = mapOf(
            7 to listOf("chat" to 9, "mail" to 5), 8 to listOf("maps" to 14), 12 to listOf("read" to 12), 13 to listOf("chat" to 10),
            17 to listOf("video" to 16), 18 to listOf("chat" to 8), 20 to listOf("video" to 34), 21 to listOf("read" to 24, "chat" to 7),
        )
        private val laptop = mapOf(
            9 to listOf("docs" to 22, "mail" to 11), 10 to listOf("docs" to 31), 11 to listOf("browser" to 18), 14 to listOf("docs" to 27),
            15 to listOf("browser" to 13, "docs" to 12), 16 to listOf("mail" to 14),
        )
        private val scale = listOf(1.0, 0.82, 1.12, 0.94, 1.2, 1.05, 0.7, 0.55, 1.1, 1.18, 1.0, 1.22, 1.08, 0.8, 0.6)

        val hours: List<UsageHourRec> = (0..14).flatMap { back ->
            val date = Ranges.addDays(TODAY, -back)
            listOf(PHONE to phone, LAPTOP to laptop).flatMap { (device, day) ->
                day.flatMap { (h, use) ->
                    use.mapNotNull { (app, min) ->
                        val start = Ranges.localToUtc(date, h * 60, TZ)
                        if (start > now) null else UsageHourRec(device, app, start, (min * 60 * scale[back]).toInt(), null)
                    }
                }
            }
        }
        val sessions: List<SessionRec> = hours.mapIndexed { i, h -> SessionRec("s$i", h.deviceId, h.appId, h.hourStart + 300_000, h.hourStart + 300_000 + h.seconds * 1000L, null) }
        val devices = listOf(
            DeviceRec(PHONE, "My phone", "android", now, "ok", (0..14).associate { Ranges.addDays(TODAY, -it) to 38L + it }, "h"),
            DeviceRec(LAPTOP, "My laptop", "desktop", now, "ok", null, "h"),
        )
        val reminders: List<Reminder> = Starters.ALL
        val events = (0..4).map {
            val at = Ranges.localToUtc(TODAY, (10 + it) * 60 + 2, TZ)
            EventRec("e$it", "starter-water", PHONE, "$at", "done", at)
        }
        val settings = AccountSettings(QuietHours("22:00", "07:00"), TZ, "", true)
    }

    private class Phone : AppController.ScreenTime {
        override fun hasAccess() = true
        override suspend fun refresh(): Today {
            val from = Ranges.localToUtc("2026-12-17", 0, Sample.TZ)
            val mine = Sample.hours.filter { it.deviceId == Sample.PHONE && it.hourStart >= from }.groupBy { it.appId }
                .map { (id, rows) -> Sample.apps.first { it.appId == id }.let { AppToday(id, it.name, it.category, rows.sumOf { r -> r.seconds }.toLong()) } }
                .sortedByDescending { it.seconds }
            return Today(LocalDate.of(2026, 12, 17), mine, mine.sumOf { it.seconds }, 38, 16 * Ranges.MIN, Tracking.OK, Sample.now)
        }
    }

    private class Data : TabsData {
        override fun now() = Sample.now
        override fun phoneZone() = Sample.TZ
        override fun selfId() = Sample.PHONE
        override fun usage(from: Long, to: Long) =
            UsageRows(Sample.hours.filter { it.hourStart in from until to }, Sample.sessions.filter { it.start < to && it.end > from }, Sample.apps, Sample.devices)
        override fun snapshot() = ReminderRunner.Snapshot(Sample.reminders, Sample.events, Sample.settings)
        override fun upcoming() = mapOf("starter-water" to Sample.now + 20 * Ranges.MIN, "starter-break" to Sample.now + 35 * Ranges.MIN)
        override fun saveReminder(before: Reminder?, after: Reminder) = true
        override fun deleteReminder(id: String) = Unit
        override fun saveSettings(patch: Map<String, JsonValue>) = Unit
        override fun syncOn() = true
        override suspend fun account() = AccountView(signedIn = true, holder = false)
        override fun newId() = "new-1"
        override val version = BuildConfig.VERSION_NAME
    }

    @Before fun optIn() {
        Assume.assumeTrue("set SCREENSHOTS=1 to render", System.getenv("SCREENSHOTS") == "1")
        shadowOf(ApplicationProvider.getApplicationContext<Application>()).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
    }

    @After fun phoneAgain() = Device.measure(360)

    private fun open(dark: Boolean = false): AppController {
        Device.measure(compose.activity.resources.configuration.smallestScreenWidthDp)
        val ob = Onboarding(MemorySecrets(), 34, MemoryReminders())
        ob.usageDone(); ob.notificationsDone(); ob.startersChosen(null)
        val model = AppController(
            scope = CoroutineScope(Dispatchers.Unconfined), dispatcher = Dispatchers.Unconfined, onboarding = ob,
            screenTime = Phone(), tabsData = Data(), signInAvailable = true,
        )
        model.start()
        model.goTab(Tab.HOME)
        compose.setContent {
            MaterialTheme(Theme.colors(dark), shapes = Theme.shapes) {
                Scaffold { inner ->
                    val screen by model.screen.collectAsState()
                    Box(Modifier.padding(inner)) { AppScreens(model, screen) }
                }
            }
        }
        return model
    }

    private fun shot(dir: String, name: String) {
        compose.waitForIdle(); Thread.sleep(250); compose.waitForIdle()
        val v = compose.activity.window.decorView
        val b = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
        v.draw(Canvas(b))
        save(b, File(out, dir), name)
    }

    private fun save(b: Bitmap, dir: File, name: String) {
        dir.mkdirs()
        if (!name.startsWith("icon")) b.setHasAlpha(false) // Play wants the banner and screenshots without an alpha channel
        File(dir, "$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun tap(text: String) {
        compose.waitUntil(5_000) { compose.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty() }
        val n = compose.onAllNodesWithText(text)[0]
        runCatching { n.performScrollTo() }
        n.performClick()
    }

    private fun tour(dir: String) {
        val m = open()
        shot(dir, "01-home")
        m.goTab(Tab.TIME)
        shot(dir, "02-day")
        m.tabs!!.goTime(week = true)
        shot(dir, "03-week")
        tap("Videos")
        shot(dir, "04-app")
        m.back()
        m.goTab(Tab.REMINDERS)
        shot(dir, "05-reminders")
        m.goTab(Tab.SETTINGS)
        shot(dir, "06-settings")
    }

    @Test fun phone() = tour("")

    @Test fun phoneDark() {
        open(dark = true)
        shot("", "07-home-dark")
    }

    @Test @Config(qualifiers = "w612dp-h1088dp-xhdpi") fun tablet7() = tour("tablet-7")

    @Test @Config(qualifiers = "w810dp-h1440dp-xhdpi") fun tablet10() = tour("tablet-10")

    /** The launcher icon's clock on its blue, edge to edge (Play rounds it), and the 1024x500 feature graphic. */
    @Test fun art() {
        val icon = compose.activity.getDrawable(R.drawable.ic_launcher)!!
        val blue = Color.parseColor("#1A56DB")
        fun square(px: Int) = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888).also {
            val c = Canvas(it)
            c.drawColor(blue)
            icon.setBounds(0, 0, px, px)
            icon.draw(c)
        }
        save(square(512), out, "icon-512")
        val b = Bitmap.createBitmap(1024, 500, Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        c.drawColor(blue)
        fun text(s: String, y: Float, size: Float, bold: Boolean) = c.drawText(s, 64f, y, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = size; color = Color.WHITE; typeface = if (bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        })
        text("My Digital", 180f, 84f, true)
        text("Wellbeing", 274f, 84f, true)
        text("Your screen time and gentle reminders,", 350f, 30f, false)
        text("across your phone and computer.", 390f, 30f, false)
        icon.setBounds(620, 70, 980, 430)
        icon.draw(c)
        save(b, out, "feature-graphic")
    }
}
