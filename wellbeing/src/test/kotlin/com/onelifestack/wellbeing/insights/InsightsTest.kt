package com.onelifestack.wellbeing.insights

import com.onelifestack.wellbeing.insights.Insights.BarInput
import com.onelifestack.core.sync.AppRec
import com.onelifestack.core.sync.DeviceRec
import com.onelifestack.core.sync.SessionRec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.Instant

/** The web's `platform/insights/insights.test.ts` (onelifestack-app e623dd99), case for case. */
class InsightsTest {
    private val H = 3_600_000L
    private val M = 60_000L
    private val apps = listOf(AppRec("yt", "YouTube", "Video", null), AppRec("ig", "Instagram", "Social", null), AppRec("ide", "Editor", "Work", null))
        .associateBy { it.appId }
    private fun utc(s: String) = Instant.parse(s).toEpochMilli()
    private fun hr(d: String, a: String, at: String, minutes: Double) = Hour(d, a, utc(at), minutes)

    // canvas sample: Pixel 7 Pro 185, Predator 141, Office PC 46 on 2026-03-10 (UTC)
    private val sample = listOf(
        hr("pixel", "yt", "2026-03-10T07:00:00Z", 60.0), hr("pixel", "ig", "2026-03-10T08:00:00Z", 50.0), hr("pixel", "yt", "2026-03-10T09:00:00Z", 45.0), hr("pixel", "ig", "2026-03-10T10:00:00Z", 30.0),
        hr("predator", "ide", "2026-03-10T09:00:00Z", 60.0), hr("predator", "yt", "2026-03-10T10:00:00Z", 41.0), hr("predator", "ide", "2026-03-10T11:00:00Z", 40.0),
        hr("office", "ide", "2026-03-10T11:00:00Z", 46.0),
    )
    private fun status(id: String, s: DeviceState, usageUntil: Long?, kind: String = "android") = DeviceStatus(id, id, kind, s, usageUntil, null)

    @Test fun sumsTheCanvasSampleAndFormats() {
        val t = Insights.totals(sample, Ranges.dayRange("2026-03-10", "UTC"), Filter(), apps)
        assertEquals(372.0, t.total, 0.0)
        assertEquals(mapOf("pixel" to 185.0, "predator" to 141.0, "office" to 46.0), t.byDevice)
        assertEquals("6h 12m", Insights.fmtMinutes(372.0))
        assertEquals("46m", Insights.fmtMinutes(46.0))
        assertEquals("0m", Insights.fmtMinutes(0.0))
        assertEquals("+18m", Insights.fmtDelta(18.0))
        assertEquals("−5m", Insights.fmtDelta(-5.0))
    }

    @Test fun filtersByDeviceAndCategory() {
        val day = Ranges.dayRange("2026-03-10", "UTC")
        assertEquals(Insights.Totals(185.0, mapOf("pixel" to 185.0)), Insights.totals(sample, day, Filter(device = "pixel"), apps))
        assertEquals(146.0, Insights.totals(sample, day, Filter(category = "Video"), apps).total, 0.0)
        val rows = Insights.appRows(sample, apps, day, Filter(category = "Video"), Insights.Prev.AVG7, "UTC")
        assertEquals(listOf("yt"), rows.map { it.appId })
        assertEquals(listOf("pixel", "predator"), rows[0].devices)
    }

    private fun base(devices: List<DeviceStatus>, now: String, hours: List<Hour> = sample) =
        BarInput(hours, apps, devices, "2026-03-10", "UTC", utc(now))

    @Test fun dayBarsTrimTheEndsButAlwaysShow6To22() {
        assertEquals(listOf("6–8", "8–10", "10–12", "12–14", "14–16", "16–18", "18–20", "20–22"), Insights.dayBars(base(emptyList(), "2026-03-10T23:00:00Z")).map { it.label })
        val early = Insights.dayBars(base(emptyList(), "2026-03-10T23:00:00Z", listOf(hr("pixel", "yt", "2026-03-10T01:00:00Z", 10.0))))
        assertEquals("0–2", early[0].label)
        assertEquals(11, early.size)
    }

    /** #40 item 7: at 01:20 today's chart started at 6–8. Before 06:00 today's chart starts where the time is now. */
    @Test fun todaysChartBefore6StartsAtTheHourNow() {
        val early = Insights.dayBars(base(emptyList(), "2026-03-10T01:20:00Z", emptyList()))
        assertEquals("0–2", early.first().label)
        assertEquals("20–22", early.last().label)
        assertEquals("4–6", Insights.dayBars(base(emptyList(), "2026-03-10T05:10:00Z", emptyList())).first().label)
        // a past day, or later in the day, is as before
        assertEquals("6–8", Insights.dayBars(base(emptyList(), "2026-03-11T01:20:00Z", emptyList())).first().label)
        assertEquals("6–8", Insights.dayBars(base(emptyList(), "2026-03-10T09:00:00Z", emptyList())).first().label)
    }

    /**
     * PR #43 re-review: every "usual" averages the earlier days that have time, as Home's line does: two days of
     * history are compared with those two, for the day's total and for each app.
     */
    @Test fun theUsualIsTheAverageOfTheEarlierDaysWithTime() {
        val hours = listOf(
            hr("pixel", "yt", "2026-03-10T07:00:00Z", 30.0),
            hr("pixel", "yt", "2026-03-09T07:00:00Z", 20.0),
            hr("pixel", "yt", "2026-03-08T07:00:00Z", 10.0),
        )
        val now = utc("2026-03-10T14:00:00Z")
        assertEquals(15.0, Insights.usualSoFar(hours, "2026-03-10", "UTC", now)!!, 0.0)
        assertEquals(15L, Insights.vsUsual(hours, "2026-03-10", "UTC", now))
        val row = Insights.appRows(hours, apps, Ranges.dayRange("2026-03-10", "UTC"), Filter(), Insights.Prev.AVG7, "UTC").single()
        assertEquals(15.0, row.trend, 0.0)
    }

    @Test fun hatchesBucketsAfterAMissingDevicesLastUsageSizedByIts7DayAverage() {
        val history = (3..9).flatMap { d -> listOf(10, 12).map { h -> hr("pixel", "yt", "2026-03-0${d}T$h:00:00Z", 14.0) } }
        val by = Insights.dayBars(base(listOf(status("pixel", DeviceState.MISSING, utc("2026-03-10T09:40:00Z"))), "2026-03-10T14:00:00Z", sample + history))
            .associate { it.label to it.missing }
        assertEquals(listOf(Segment("pixel", 14.0)), by["10–12"])
        assertEquals(listOf(Segment("pixel", 14.0)), by["12–14"])
        assertEquals(emptyList<Segment>(), by["8–10"])
        assertEquals(emptyList<Segment>(), by["14–16"])
        val here = Insights.dayBars(base(listOf(status("pixel", DeviceState.HERE, utc("2026-03-10T09:40:00Z"))), "2026-03-10T14:00:00Z", sample + history))
        assertEquals(emptyList<Segment>(), here.flatMap { it.missing })
    }

    @Test fun bucketsOfA23And25HourDstDaySumToTheDayTotal() {
        for ((date, hoursLong, total) in listOf(Triple("2026-03-29", 23, 230.0), Triple("2026-10-25", 25, 250.0))) {
            val r = Ranges.dayRange(date, "Europe/London")
            assertEquals(hoursLong * H, r.end - r.start)
            val hours = generateSequence(r.start) { it + H }.takeWhile { it < r.end }.map { Hour("d", "yt", it, 10.0) }.toList()
            val bars = Insights.dayBars(BarInput(hours, apps, emptyList(), date, "Europe/London", r.end))
            assertEquals(total, bars.flatMap { it.segments }.sumOf { it.minutes }, 0.0)
            assertEquals(12, bars.size)
        }
    }

    @Test fun usesTheAccountsDateForToday() {
        assertEquals("2026-06-11", Ranges.dateIn(utc("2026-06-10T23:30:00Z"), "Europe/London"))
        assertEquals("2026-06-10", Ranges.dateIn(utc("2026-06-10T23:30:00Z"), "UTC"))
        assertEquals("2026-06-10", Ranges.dateIn(utc("2026-06-11T02:00:00Z"), "America/Los_Angeles"))
    }

    @Test fun theWeekStartsOnMondayAndMakesMonToSunBars() {
        val w = Ranges.weekRange("2026-03-15", "UTC") // a Sunday
        assertEquals(utc("2026-03-09T00:00:00Z"), w.start)
        assertEquals(utc("2026-03-16T00:00:00Z"), w.end)
        val bars = Insights.weekBars(BarInput(sample, apps, emptyList(), "2026-03-10", "UTC", utc("2026-03-12T00:00:00Z")))
        assertEquals(Insights.WEEK_LABELS, bars.map { it.label })
        assertEquals(372.0, bars[1].total, 0.0)
    }

    @Test fun vsUsualIsMinutesBelowThe7DayAverageToTheSameHour() {
        val hours = (3..9).flatMap { d -> listOf(hr("p", "yt", "2026-03-0${d}T09:00:00Z", 60.0), hr("p", "yt", "2026-03-0${d}T20:00:00Z", 99.0)) } +
            hr("p", "yt", "2026-03-10T09:00:00Z", 22.0)
        assertEquals(-38L, Insights.vsUsual(hours, "2026-03-10", "UTC", utc("2026-03-10T12:00:00Z")))
    }

    @Test fun webDevicesAreNeverMissingOrHatched() {
        val st = Insights.deviceStatus("w", "W", "web", false, null, false, null, utc("2026-03-10T12:00:00Z"))
        assertEquals(DeviceState.SYNCING, st.status)
        val bars = Insights.dayBars(BarInput(sample, apps, listOf(status("w", DeviceState.MISSING, null, kind = "web")), "2026-03-10", "UTC", utc("2026-03-10T14:00:00Z")))
        assertEquals(emptyList<Segment>(), bars.flatMap { it.missing })
    }

    @Test fun hatchesWith0MinutesWithNoHistoryAndFromTheStartForUsageUntilNull() {
        val bars = Insights.dayBars(BarInput(emptyList(), apps, listOf(status("pixel", DeviceState.MISSING, null)), "2026-03-10", "UTC", utc("2026-03-10T10:00:00Z")))
        assertEquals(8, bars.size) // hatching does not widen the chart
        assertEquals("6–8", bars[0].label)
        assertEquals(listOf(Segment("pixel", 0.0)), bars[0].missing)
        assertEquals(emptyList<Segment>(), bars[2].missing) // 10-12 starts at now
    }

    @Test fun lastWeekTrendComparesWithTheSameLocalWeekAcrossDst() {
        val lon = "Europe/London"
        val week = Ranges.weekRange("2026-03-30", lon)
        val prevWeek = Ranges.weekRange("2026-03-23", lon)
        val hours = listOf(Hour("d", "yt", week.start + 5 * H, 30.0), Hour("d", "yt", prevWeek.start + 5 * H, 10.0))
        assertEquals(20.0, Insights.appRows(hours, apps, week, Filter(), Insights.Prev.LAST_WEEK, lon)[0].trend, 0.0)
        val edge = listOf(Hour("d", "yt", week.start, 30.0), Hour("d", "yt", prevWeek.start, 10.0))
        assertEquals(20.0, Insights.appRows(edge, apps, week, Filter(), Insights.Prev.LAST_WEEK, lon)[0].trend, 0.0)
        val day = Ranges.dayRange("2026-03-30", lon)
        val e2 = listOf(Hour("d", "yt", day.start, 21.0), Hour("d", "yt", Ranges.dayRange("2026-03-29", lon).start, 70.0))
        // the usual averages the earlier days with time (one here), as Home's "than usual" (PR #43 re-review)
        assertEquals(-49.0, Insights.appRows(e2, apps, day, Filter(), Insights.Prev.AVG7, lon)[0].trend, 0.0)
    }

    @Test fun vsUsualCutsAtTheSameLocalTimeOnADstDay() {
        val lon = "Europe/London"
        val hours = (1..7).map { k -> Hour("d", "yt", Ranges.dayRange("2026-03-%02d".format(29 - k), lon).start + 5 * H, 60.0) } +
            Hour("d", "yt", Ranges.dayRange("2026-03-29", lon).start + 4 * H, 30.0)
        assertEquals(-30L, Insights.vsUsual(hours, "2026-03-29", lon, utc("2026-03-29T05:30:00Z")))
    }

    private fun s(a: Long, b: Long) = SessionRec("$a", "d", "yt", a * M, b * M, null)

    @Test fun longestStretchMergesA3MinuteGapAndSplitsAt6() {
        val r = Range(0, 600 * M)
        assertEquals(40.0, Insights.longestStretch(listOf(s(0, 20), s(23, 40)), r), 0.0)
        assertEquals(20.0, Insights.longestStretch(listOf(s(0, 20), s(26, 40)), r), 0.0)
        assertEquals(0.0, Insights.longestStretch(emptyList(), r), 0.0)
    }

    @Test fun sumsPickupsNullWhenNobodySendsThem() {
        fun d(id: String, p: Map<String, Long>? = null) = DeviceRec(id, id, "android", null, "ok", p, "h")
        assertNull(Insights.pickups(listOf(d("a"), d("b")), "2026-03-10"))
        assertEquals(42L, Insights.pickups(listOf(d("a", mapOf("2026-03-10" to 30L)), d("b", mapOf("2026-03-10" to 12L)), d("c")), "2026-03-10"))
    }

    @Test fun appWeekFindsTheBusiest90Minutes() {
        val sessions = listOf("09", "10", "11").map { SessionRec(it, "d", "yt", utc("2026-03-${it}T22:00:00Z"), utc("2026-03-${it}T23:30:00Z"), null) } +
            SessionRec("x", "d", "ig", utc("2026-03-09T08:00:00Z"), utc("2026-03-09T09:00:00Z"), null)
        val hours = listOf(hr("d", "yt", "2026-03-09T22:00:00Z", 60.0), hr("d", "yt", "2026-03-09T23:00:00Z", 30.0), hr("d", "yt", "2026-03-02T22:00:00Z", 20.0))
        val w = Insights.appWeek(hours, sessions, "yt", "2026-03-10", "UTC")
        assertEquals(Insights.Peak("22:00", "23:30"), w.peak)
        assertEquals(90.0, w.total, 0.0)
        assertEquals(70.0, w.vsLastWeek, 0.0)
        assertEquals(7, w.bars.size)
        assertNull(Insights.appWeek(emptyList(), emptyList(), "yt", "2026-03-10", "UTC").peak)
    }

    // ---- one row per app name: the rules of onelifestack-app fix/st-small-three, as its insights.test.ts "one row per
    // app name" is described in the issue (the web's source not compared here) ----

    // the desktop records one product's programs apart, and the phone has its own id for the same app
    private val ols = listOf(
        AppRec("ols.exe", "OneLifeStack", "Work", null),
        AppRec("ols-setup.exe", " onelifestack ", "Other", null),
        AppRec("com.onelifestack.app", "OneLifeStack", "Work", null),
        AppRec("yt", "YouTube", "Video", null),
        AppRec("blank", "  ", "Other", null),
    ).associateBy { it.appId }

    @Test fun appKeyIsTheTrimmedLowercasedNameOrTheId() {
        assertEquals("onelifestack", Insights.appKey("ols-setup.exe", ols["ols-setup.exe"]))
        assertEquals("no.meta", Insights.appKey("no.meta", null))
        assertEquals("blank", Insights.appKey("blank", ols["blank"]))
        assertEquals(setOf("ols.exe", "ols-setup.exe", "com.onelifestack.app"), Insights.sameApp("ols.exe", ols))
        assertEquals(setOf("yt"), Insights.sameApp("yt", ols))
        assertEquals(setOf("no.meta"), Insights.sameApp("no.meta", ols))
    }

    @Test fun oneRowPerAppNameSummingEveryIdAndDevice() {
        val day = Ranges.dayRange("2026-03-10", "UTC")
        val hours = listOf(
            hr("pc", "ols.exe", "2026-03-10T09:00:00Z", 30.0),
            hr("pc", "ols-setup.exe", "2026-03-10T10:00:00Z", 5.0),
            hr("pixel", "com.onelifestack.app", "2026-03-10T11:00:00Z", 20.0),
            hr("pixel", "yt", "2026-03-10T12:00:00Z", 40.0),
            hr("pixel", "no.meta", "2026-03-10T12:00:00Z", 10.0),
            // the days before: the trend sums the same ids
            hr("pc", "ols-setup.exe", "2026-03-09T09:00:00Z", 35.0),
            hr("pixel", "com.onelifestack.app", "2026-03-08T09:00:00Z", 35.0),
        )
        val rows = Insights.appRows(hours, ols, day, Filter(), Insights.Prev.AVG7, "UTC")
        assertEquals(listOf("ols.exe", "yt", "no.meta"), rows.map { it.appId }) // the id with the most minutes
        val o = rows[0]
        assertEquals(55.0, o.minutes, 0.0)
        assertEquals("OneLifeStack", o.name)
        assertEquals("Work", o.category)
        assertEquals(listOf("pc", "pixel"), o.devices)
        assertEquals(55.0 - 70.0 / 2, o.trend, 1e-9) // two earlier days have time
        assertEquals("no.meta", rows[2].name)
    }

    @Test fun aTieGoesToTheSmallestId() {
        val day = Ranges.dayRange("2026-03-10", "UTC")
        val hours = listOf(hr("pc", "ols.exe", "2026-03-10T09:00:00Z", 20.0), hr("pixel", "com.onelifestack.app", "2026-03-10T11:00:00Z", 20.0))
        val rows = Insights.appRows(hours, ols, day, Filter(), Insights.Prev.AVG7, "UTC")
        assertEquals(listOf("com.onelifestack.app"), rows.map { it.appId })
        assertEquals(40.0, rows[0].minutes, 0.0)
    }

    @Test fun theDeviceAndCategoryFiltersApplyPerHourBeforeGrouping() {
        val day = Ranges.dayRange("2026-03-10", "UTC")
        val hours = listOf(
            hr("pc", "ols.exe", "2026-03-10T09:00:00Z", 30.0),
            hr("pc", "ols-setup.exe", "2026-03-10T10:00:00Z", 45.0),
            hr("pixel", "com.onelifestack.app", "2026-03-10T11:00:00Z", 20.0),
        )
        val phone = Insights.appRows(hours, ols, day, Filter(device = "pixel"), Insights.Prev.AVG7, "UTC")
        assertEquals(listOf("com.onelifestack.app"), phone.map { it.appId })
        assertEquals(20.0, phone[0].minutes, 0.0)
        assertEquals(listOf("pixel"), phone[0].devices)
        // the setup's hour is "Other": left out before grouping, so it neither adds minutes nor becomes the row's id
        val work = Insights.appRows(hours, ols, day, Filter(category = "Work"), Insights.Prev.AVG7, "UTC")
        assertEquals(listOf("ols.exe"), work.map { it.appId })
        assertEquals(50.0, work[0].minutes, 0.0)
        assertEquals("ols-setup.exe", Insights.appRows(hours, ols, day, Filter(), Insights.Prev.AVG7, "UTC")[0].appId)
    }

    @Test fun theAppsPageCoversEveryIdOfTheSameName() {
        val ids = Insights.sameApp("ols.exe", ols)
        val hours = listOf(
            hr("pc", "ols.exe", "2026-03-09T22:00:00Z", 30.0),
            hr("pixel", "com.onelifestack.app", "2026-03-10T09:00:00Z", 20.0),
            hr("pixel", "yt", "2026-03-10T10:00:00Z", 50.0),
            hr("pc", "ols-setup.exe", "2026-03-02T09:00:00Z", 10.0),
        )
        val sessions = listOf(
            SessionRec("a", "pc", "ols.exe", utc("2026-03-09T22:00:00Z"), utc("2026-03-09T22:30:00Z"), null),
            SessionRec("b", "pixel", "com.onelifestack.app", utc("2026-03-10T22:30:00Z"), utc("2026-03-10T23:30:00Z"), null),
            SessionRec("c", "pixel", "yt", utc("2026-03-11T08:00:00Z"), utc("2026-03-11T12:00:00Z"), null),
        )
        val w = Insights.appWeek(hours, sessions, ids, "2026-03-10", "UTC")
        assertEquals(50.0, w.total, 0.0)
        assertEquals(40.0, w.vsLastWeek, 0.0)
        assertEquals(Insights.Peak("22:00", "23:30"), w.peak) // both ids' sessions, not YouTube's
        assertEquals(listOf("pc"), w.bars[0].segments.map { it.deviceId })
        assertEquals(listOf("pixel"), w.bars[1].segments.map { it.deviceId })
    }

    /** Review 1: an id with hours but no app_meta (key: its id) still belongs to the page of the row it is summed in. */
    @Test fun theRowsPageFindsAnIdWithNoMetaUnderTheSameKey() {
        val apps = mapOf("bar" to AppRec("bar", "Foo", "Work", null))
        val hours = listOf(hr("pc", "foo", "2026-03-10T09:00:00Z", 10.0), hr("pixel", "bar", "2026-03-10T10:00:00Z", 20.0))
        val row = Insights.appRows(hours, apps, Ranges.dayRange("2026-03-10", "UTC"), Filter(), Insights.Prev.AVG7, "UTC").single()
        assertEquals("bar", row.appId)
        val ids = Insights.sameApp(row.appId, apps, hours.map { it.appId })
        assertEquals(setOf("bar", "foo"), ids)
        assertEquals(row.minutes, Insights.appWeek(hours, emptyList(), ids, "2026-03-10", "UTC").total, 0.0)
    }

    /** The week view's trend (against last week) sums every id of the app too. */
    @Test fun theLastWeekTrendSumsEveryIdOfTheApp() {
        val week = Ranges.weekRange("2026-03-10", "UTC")
        val hours = listOf(
            hr("pc", "ols.exe", "2026-03-10T09:00:00Z", 30.0),
            hr("pc", "ols-setup.exe", "2026-03-03T09:00:00Z", 5.0),
            hr("pixel", "com.onelifestack.app", "2026-03-04T09:00:00Z", 10.0),
        )
        val rows = Insights.appRows(hours, ols, week, Filter(), Insights.Prev.LAST_WEEK, "UTC")
        assertEquals(15.0, rows.single().trend, 0.0)
    }

    @Test fun deviceStatusGivesEachOfTheFiveStates() {
        val now = utc("2026-03-10T12:00:00Z")
        fun meta(usageUntil: Long? = now - 10 * M, tracking: String = "ok") = DeviceRec("d", "D", "android", usageUntil, tracking, null, "h")
        fun st(sync: Boolean = true, current: Boolean = false, lastSeen: Long? = now - 5 * M, m: DeviceRec? = meta()) =
            Insights.deviceStatus("d", "D", "android", sync, lastSeen, current, m, now).status
        assertEquals(DeviceState.HERE, st(current = true, m = null))
        assertEquals(DeviceState.PAUSED, st(sync = false))
        assertEquals(DeviceState.MISSING, st(m = null))
        assertEquals(DeviceState.MISSING, st(lastSeen = now - 25 * H))
        assertEquals(DeviceState.MISSING, st(m = meta(tracking = "no_access")))
        assertEquals(DeviceState.BEHIND, st(m = meta(usageUntil = now - 90 * M)))
        assertEquals(DeviceState.SYNCING, st())
    }
}
