package com.onelifestack.wellbeing.handover

import com.onelifestack.core.handover.Handover
import com.onelifestack.wellbeing.sync.NoOutbox
import com.onelifestack.wellbeing.usage.MemoryLocalStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneOffset
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Review #6: the import is off Home's refresh. It runs on the background job and once in the background after the
 * person says yes, one at a time, with an overall deadline, so a main app slow to page never holds anything up.
 */
class MainAppImportTest {
    private val t = 1_764_583_200_000L
    private val raw = MemoryLocalStore()
    private val db = NoOutbox(raw)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val release = CountDownLatch(1)
    private val paging = CountDownLatch(1)

    /** A main app whose every page takes 10 s (a cold start on a slow phone, a busy binder). */
    private val slow = object : MainApp {
        val fake = FakeMainApp().apply { rows[Handover.Kind.HOURS] = listOf(Handover.Hour("com.a", t, 60)) }
        override fun lookup() = fake.lookup()
        override fun page(kind: Handover.Kind, after: String?): Handover.Page {
            paging.countDown()
            release.await(10, TimeUnit.SECONDS)
            return fake.page(kind, after)
        }
        override fun imported() = fake.imported()
        override fun syncChanged(on: Boolean) = fake.syncChanged(on)
    }

    @After fun tearDown() {
        release.countDown()
        scope.cancel()
    }

    private fun importer(main: MainApp, clock: () -> Long = { System.nanoTime() / 1_000_000 }, deadlineMs: Long = ImportFromMainApp.DEADLINE_MS) =
        ImportFromMainApp(store = { db }, main = main, self = { "local-uuid" }, now = { t }, zone = { ZoneOffset.UTC }, clock = clock, deadlineMs = deadlineMs)

    @Test fun startingTheImportReturnsAtOnceWhileThePagesTakeTenSeconds() {
        val imports = MainAppImport(importer = { importer(slow) }, scope = scope)
        val began = System.nanoTime()
        imports.start()
        val ms = (System.nanoTime() - began) / 1_000_000
        assertTrue("returned in $ms ms", ms < 1_000)
        assertTrue("nothing written yet", raw.kvs.isEmpty())
        // and a second run (the job) meanwhile doesn't queue behind it: it returns at once, having done nothing
        assertTrue("the background import is reading", paging.await(5, TimeUnit.SECONDS))
        val began2 = System.nanoTime()
        assertNull(runBlocking { imports.runNow() })
        assertTrue((System.nanoTime() - began2) / 1_000_000 < 1_000)
    }

    @Test fun anImportPastItsDeadlineStopsWithoutWritingAnything() {
        var clock = 0L
        val main = object : MainApp by slow {
            override fun page(kind: Handover.Kind, after: String?): Handover.Page {
                clock += 10_000 // each page takes 10 s
                return slow.fake.page(kind, after)
            }
        }
        val r = importer(main, clock = { clock }, deadlineMs = 25_000).run()
        assertEquals(ImportFromMainApp.Result.TooSlow, r)
        assertTrue("all or nothing: nothing written", raw.hours.isEmpty() && raw.kvs.isEmpty())
        assertEquals("the main app isn't told", 0, slow.fake.told)
    }

    @Test fun theJobsRunImportsAndReports() = runBlocking {
        var reported: ImportFromMainApp.Result? = null
        val fake = FakeMainApp().apply { rows[Handover.Kind.HOURS] = listOf(Handover.Hour("com.a", t, 60)) }
        val imports = MainAppImport(importer = { importer(fake) }, scope = scope, done = { reported = it })
        val r = imports.runNow()
        assertTrue(r is ImportFromMainApp.Result.Imported)
        assertEquals(r, reported)
        assertEquals(1, fake.told)
    }

    @Test fun notOnboardedNothingRuns() = runBlocking {
        val imports = MainAppImport(importer = { null }, scope = scope)
        assertNull(imports.runNow())
    }
}
