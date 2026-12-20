package se.trackky.sync

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.ListenableWorker
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.testing.WorkManagerTestInitHelper
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import se.trackky.data.CompositeUpdater
import se.trackky.data.TrackkyRepository
import se.trackky.data.WidgetUpdater
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
class SyncWorkTest {
    private lateinit var context: Context
    private lateinit var h: SyncHarness
    private lateinit var runner: SyncRunner
    private lateinit var wm: WorkManager
    private lateinit var scheduler: SyncScheduler

    private val factory =
        object : WorkerFactory() {
            override fun createWorker(
                appContext: Context,
                workerClassName: String,
                workerParameters: WorkerParameters,
            ): ListenableWorker? =
                if (workerClassName ==
                    SyncWorker::class.java.name
                ) {
                    SyncWorker(appContext, workerParameters, runner)
                } else {
                    null
                }
        }

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        h = SyncHarness(context)
        runner = SyncRunner(h.engine, h.prefs, h.network)
        WorkManagerTestInitHelper.initializeTestWorkManager(
            context,
            Configuration
                .Builder()
                .setExecutor(SynchronousExecutor())
                .setWorkerFactory(factory)
                .build(),
        )
        wm = WorkManager.getInstance(context)
        scheduler = SyncScheduler(lazyOf(wm))
    }

    @After
    fun tearDown() = h.close()

    private fun infos(name: String) = wm.getWorkInfosForUniqueWork(name).get()

    private fun runWorker(attempt: Int = 0): ListenableWorker.Result =
        runBlocking {
            TestListenableWorkerBuilder<SyncWorker>(context)
                .setWorkerFactory(factory)
                .setRunAttemptCount(attempt)
                .build()
                .doWork()
        }

    @Test
    fun enabling_schedulesPeriodicEvery15Min_andAnExpeditedOneOff_withNetworkConstraint() {
        scheduler.settingsChanged(true)
        val periodic = infos(SyncScheduler.PERIODIC).single()
        val oneOff = infos(SyncScheduler.ONE_OFF).single()
        assertEquals(WorkInfo.State.ENQUEUED, periodic.state)
        assertEquals(TimeUnit.MINUTES.toMillis(15), periodic.periodicityInfo!!.repeatIntervalMillis)
        assertEquals(androidx.work.NetworkType.CONNECTED, periodic.constraints.requiredNetworkType)
        assertEquals(androidx.work.NetworkType.CONNECTED, oneOff.constraints.requiredNetworkType)
    }

    @Test
    fun theOneOffRunsOnceTheNetworkIsThere_andSyncs() {
        h.enqueueSync()
        scheduler.settingsChanged(true)
        val id = infos(SyncScheduler.ONE_OFF).single().id
        WorkManagerTestInitHelper.getTestDriver(context)!!.setAllConstraintsMet(id)
        val done =
            runBlocking {
                kotlinx.coroutines.withTimeout(10_000) { wm.getWorkInfoByIdFlow(id).first { it!!.state.isFinished } }
            }
        assertEquals(WorkInfo.State.SUCCEEDED, done!!.state)
        assertEquals(1, h.server.requestCount)
    }

    @Test
    fun periodicRuns_whenItsPeriodIsDue() {
        h.enqueueSync()
        scheduler.settingsChanged(true)
        val id = infos(SyncScheduler.PERIODIC).single().id
        val driver = WorkManagerTestInitHelper.getTestDriver(context)!!
        driver.setAllConstraintsMet(id)
        driver.setPeriodDelayMet(id)
        assertEquals(
            "/api/sync",
            h.server
                .takeRequest(10, TimeUnit.SECONDS)!!
                .url.encodedPath,
        )
    }

    @Test
    fun enablingTwice_keepsOneUniquePeriodicWork() {
        scheduler.settingsChanged(true)
        scheduler.settingsChanged(true)
        scheduler.onAppStart(true)
        assertEquals(1, infos(SyncScheduler.PERIODIC).size)
        assertEquals(1, infos(SyncScheduler.ONE_OFF).filter { !it.state.isFinished }.size)
    }

    @Test
    fun manyTaps_doNotPileUpWork() {
        repeat(5) { scheduler.requestSync() }
        assertEquals(1, infos(SyncScheduler.ONE_OFF).size)
    }

    @Test
    fun disabling_cancelsEverything() {
        scheduler.settingsChanged(true)
        scheduler.settingsChanged(false)
        assertTrue(infos(SyncScheduler.PERIODIC).all { it.state == WorkInfo.State.CANCELLED })
        assertTrue(infos(SyncScheduler.ONE_OFF).all { it.state == WorkInfo.State.CANCELLED })
    }

    @Test
    fun appStart_withSyncOff_touchesNothing() {
        scheduler.onAppStart(false)
        assertTrue(infos(SyncScheduler.PERIODIC).isEmpty())
        assertTrue(infos(SyncScheduler.ONE_OFF).isEmpty())
    }

    @Test
    fun localWrites_requestASync_butMergedRowsDoNot() {
        val trigger = SyncTrigger(h.prefs, scheduler)
        val repo =
            TrackkyRepository(
                h.db.trackerDao(),
                h.db.eventDao(),
                h.clock,
                CompositeUpdater(listOf(WidgetUpdater { }, trigger)),
            )
        runBlocking {
            h.db.trackerDao().insert(se.trackky.data.tracker("t1"))
            repo.logEvent("t1", se.trackky.data.EventSource.TILE)
        }
        assertEquals(1, infos(SyncScheduler.ONE_OFF).size)
        wm.cancelAllWork().result.get()
        // A merge goes through RoomSyncLocal, which only knows the surface updater, not the trigger.
        h.enqueueSync(trackers = listOf(wireTracker("t2")))
        runBlocking { h.engine.run() }
        assertEquals(WorkInfo.State.CANCELLED, infos(SyncScheduler.ONE_OFF).single().state)
    }

    @Test
    fun trigger_staysQuietWhenSyncIsOffOrBlocked() {
        val trigger = SyncTrigger(h.prefs, scheduler)
        h.prefs.updateSettings(
            h.prefs.state.value.settings
                .copy(enabled = false),
        )
        trigger.refresh()
        assertTrue(infos(SyncScheduler.ONE_OFF).isEmpty())
        h.prefs.updateSettings(
            h.prefs.state.value.settings
                .copy(enabled = true),
        )
        h.prefs.setBlocked("auth")
        trigger.refresh()
        assertTrue(infos(SyncScheduler.ONE_OFF).isEmpty())
    }

    // --- the worker's result mapping --------------------------------------------------------------------

    @Test
    fun worker_success() {
        h.enqueueSync()
        assertEquals(ListenableWorker.Result.success(), runWorker())
    }

    @Test
    fun worker_networkAndServerErrors_retryWithBackoff_untilTheAttemptLimit() {
        h.enqueue(500, """{"error":"x","code":"internal","request_id":"r"}""")
        assertEquals(ListenableWorker.Result.retry(), runWorker())
        h.enqueue(500, """{"error":"x","code":"internal","request_id":"r"}""")
        assertEquals(ListenableWorker.Result.failure(), runWorker(attempt = 5))
    }

    @Test
    fun worker_authError_doesNotRetry_andLaterScheduledRunsDoNothingUntilSettingsChange() {
        h.enqueue(401, """{"error":"x","code":"unauthorized","request_id":"r"}""")
        assertEquals(ListenableWorker.Result.failure(), runWorker())
        assertEquals(1, h.server.requestCount)
        // Blocked: no further request is made.
        assertEquals(ListenableWorker.Result.success(), runWorker())
        assertEquals(1, h.server.requestCount)
        // The user changes the token in settings: syncing resumes.
        h.prefs.setBlocked(null)
        h.enqueueSync()
        assertEquals(ListenableWorker.Result.success(), runWorker())
        assertEquals(2, h.server.requestCount)
    }

    @Test
    fun worker_badRequest_doesNotRetry() {
        h.enqueue(422, """{"error":"x","code":"validation_failed","request_id":"r"}""")
        assertEquals(ListenableWorker.Result.failure(), runWorker())
    }

    @Test
    fun worker_respectsSyncOff() {
        h.prefs.updateSettings(
            h.prefs.state.value.settings
                .copy(enabled = false),
        )
        assertEquals(ListenableWorker.Result.success(), runWorker())
        assertEquals(0, h.server.requestCount)
    }

    @Test
    fun runner_neverRunsTwoSyncsAtOnce() {
        h.enqueueSync()
        h.enqueueSync()
        val results =
            runBlocking {
                kotlinx.coroutines.coroutineScope {
                    listOf(
                        async(kotlinx.coroutines.Dispatchers.IO) { runner.runScheduled() },
                        async(kotlinx.coroutines.Dispatchers.IO) { runner.runManual() },
                    ).map { it.await() }
                }
            }
        assertTrue(results.all { it is RunOutcome.Done })
        // Sequential: the second sync saw the cursor stored by the first.
        val first = h.takeSync()
        val second = h.takeSync()
        assertEquals(null, first.since)
        assertEquals("c1", second.since)
        assertEquals(2, h.server.requestCount)
    }

    private fun periodMillis() =
        infos(SyncScheduler.PERIODIC)
            .single {
                !it.state.isFinished
            }.periodicityInfo!!
            .repeatIntervalMillis

    @Test
    fun everyInterval_mapsToItsPeriodicRequest() {
        val expected =
            mapOf(
                SyncInterval.MIN_15 to 15L,
                SyncInterval.MIN_30 to 30L,
                SyncInterval.HOUR_1 to 60L,
                SyncInterval.HOUR_6 to 360L,
            )
        for ((interval, minutes) in expected) {
            scheduler.settingsChanged(true, interval)
            assertEquals(interval.key, TimeUnit.MINUTES.toMillis(minutes), periodMillis())
        }
    }

    @Test
    fun changingTheInterval_updatesTheSameUniqueWork_withoutAnExtraSync() {
        scheduler.settingsChanged(true, SyncInterval.MIN_15)
        val oneOffBefore = infos(SyncScheduler.ONE_OFF).map { it.id }
        scheduler.intervalChanged(true, SyncInterval.HOUR_6)
        assertEquals(TimeUnit.HOURS.toMillis(6), periodMillis())
        assertEquals(1, infos(SyncScheduler.PERIODIC).filter { !it.state.isFinished }.size)
        assertEquals(oneOffBefore, infos(SyncScheduler.ONE_OFF).map { it.id })
    }

    @Test
    fun manual_cancelsThePeriodicWork_butKeepsTheOneOffSync() {
        scheduler.settingsChanged(true, SyncInterval.MIN_30)
        scheduler.intervalChanged(true, SyncInterval.MANUAL)
        assertTrue(infos(SyncScheduler.PERIODIC).all { it.state == WorkInfo.State.CANCELLED })
        scheduler.requestSync()
        assertTrue(infos(SyncScheduler.ONE_OFF).any { !it.state.isFinished })
    }

    @Test
    fun manual_atEnableAndAppStart_neverSchedulesPeriodicWork() {
        scheduler.settingsChanged(true, SyncInterval.MANUAL)
        scheduler.onAppStart(true, SyncInterval.MANUAL)
        assertTrue(infos(SyncScheduler.PERIODIC).none { !it.state.isFinished })
        assertTrue(infos(SyncScheduler.ONE_OFF).any { !it.state.isFinished })
    }

    @Test
    fun appStart_usesTheStoredInterval() {
        scheduler.onAppStart(true, SyncInterval.HOUR_1)
        assertEquals(TimeUnit.HOURS.toMillis(1), periodMillis())
    }

    @Test
    fun intervalChange_whileSyncIsOff_schedulesNothing() {
        scheduler.intervalChanged(false, SyncInterval.MIN_30)
        assertTrue(infos(SyncScheduler.PERIODIC).isEmpty())
    }

    @Test
    fun theInterval_isStoredAndReloaded_andAnUnknownValueFallsBackToTheDefault() {
        h.prefs.updateSettings(
            h.prefs.state.value.settings
                .copy(interval = SyncInterval.HOUR_6),
        )
        assertEquals(SyncInterval.HOUR_6, h.prefs.state.value.settings.interval)
        assertEquals(SyncInterval.MANUAL, SyncInterval.fromKey("manual"))
        assertEquals(SyncInterval.DEFAULT, SyncInterval.fromKey("bogus"))
        assertEquals(SyncInterval.DEFAULT, SyncInterval.fromKey(null))
    }
}
