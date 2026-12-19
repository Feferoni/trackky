package se.trackky.data

import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import se.trackky.FakeClock
import java.time.Instant
import java.time.ZoneOffset
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
class TrackerDeleteTest {
    private val clock = FakeClock(Instant.parse("2026-12-19T12:00:00Z"), ZoneOffset.UTC)
    private val refreshes = AtomicInteger()
    private lateinit var db: TrackkyDatabase
    private lateinit var repo: TrackkyRepository

    @Before
    fun setUp() {
        db = inMemoryDb(ApplicationProvider.getApplicationContext())
        repo = TrackkyRepository(db.trackerDao(), db.eventDao(), clock, WidgetUpdater { refreshes.incrementAndGet() })
    }

    @After
    fun tearDown() = db.close()

    @Test
    fun delete_hidesTrackerAndEventsEverywhereAtOnce_andKeepsATombstone() =
        runBlocking {
            val nowMs = clock.now().toEpochMilli()
            db.trackerDao().insert(tracker("a"))
            db.trackerDao().insert(tracker("b", sortOrder = 1))
            db.eventDao().insert(event("e1", "a", nowMs))
            db.eventDao().insert(event("e2", "b", nowMs))
            val before = refreshes.get()

            val tombstone = repo.deleteTracker("a")!!

            assertTrue(tombstone.deleted)
            assertEquals(nowMs, tombstone.updatedAt)
            assertEquals(listOf("b"), repo.trackers().first().map { it.id })
            assertEquals(listOf("b"), repo.allTrackers().first().map { it.id })
            assertNull(repo.tracker("a"))
            assertEquals(listOf("e2"), repo.todayEvents().first().map { it.id })
            assertEquals(0, repo.todayCount("a").first())
            assertNull(db.eventDao().latestLive("a"))
            assertEquals(1, db.eventDao().countLive())
            assertEquals(1, db.eventDao().countUnsynced())
            assertEquals(before + 1, refreshes.get())
            // The tombstone row is what sync pushes.
            assertEquals(listOf("a", "b"), db.syncDao().allTrackers().map { it.id })
            assertTrue(db.syncDao().tracker("a")!!.deleted)
            assertEquals(listOf("e2"), db.syncDao().unsyncedEvents().map { it.id })
        }

    @Test
    fun delete_usesAStrictlyNewerUpdatedAt_evenWhenTheClockIsBehind() =
        runBlocking {
            db.trackerDao().insert(tracker("a").copy(updatedAt = clock.now().toEpochMilli() + 5_000))
            val tombstone = repo.deleteTracker("a")!!
            assertEquals(clock.now().toEpochMilli() + 5_001, tombstone.updatedAt)
        }

    @Test
    fun delete_ofUnknownOrAlreadyDeletedTracker_isIgnored() =
        runBlocking {
            db.trackerDao().insert(tracker("a"))
            assertNull(repo.deleteTracker("nope"))
            repo.deleteTracker("a")
            val refreshed = refreshes.get()
            assertNull(repo.deleteTracker("a"))
            assertEquals(refreshed, refreshes.get())
        }

    @Test
    fun deletedTracker_cannotBeLoggedTo_orRenamed() =
        runBlocking {
            db.trackerDao().insert(tracker("a"))
            repo.deleteTracker("a")
            assertEquals(
                TrackerError.NOT_FOUND,
                (repo.updateTracker("a", "x", "coffee", TrackerColors.palette[0]) as TrackerResult.Invalid).error,
            )
            val logged = runCatching { repo.logEvent("a", EventSource.APP) }
            assertTrue(logged.exceptionOrNull() is IllegalArgumentException)
        }
}
