package se.trackky.data

import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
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
class HistoryQueryTest {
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

    private suspend fun seed() {
        db.trackerDao().insert(tracker("a"))
        db.trackerDao().insert(tracker("b", sortOrder = 1))
        db.trackerDao().insert(tracker("old", sortOrder = 2, archived = true))
        db.eventDao().insert(event("a1", "a", 1_000))
        db.eventDao().insert(event("a2", "a", 2_000))
        db.eventDao().insert(event("b1", "b", 2_000, createdAt = 5))
        db.eventDao().insert(event("b2", "b", 3_000))
        db.eventDao().insert(event("o1", "old", 1_500))
        db.eventDao().insert(event("gone", "a", 2_500, deleted = true))
    }

    private suspend fun ids(q: EventQuery = EventQuery()) = repo.history(q, 100).first().map { it.id }

    @Test
    fun noFilter_listsEveryLiveEventNewestFirst_archivedTrackersIncluded() =
        runBlocking {
            seed()
            // Equal timestamps: later createdAt first, so a2 (createdAt 2000) before b1 (createdAt 5).
            assertEquals(listOf("b2", "a2", "b1", "o1", "a1"), ids())
            assertEquals(5, repo.historyCount(EventQuery()).first())
        }

    @Test
    fun trackerFilter_isMultiSelect() =
        runBlocking {
            seed()
            assertEquals(listOf("a2", "a1"), ids(EventQuery(setOf("a"))))
            assertEquals(listOf("b2", "a2", "b1", "a1"), ids(EventQuery(setOf("a", "b"))))
            assertEquals(listOf("o1"), ids(EventQuery(setOf("old"))))
            assertEquals(emptyList<String>(), ids(EventQuery(setOf("nobody"))))
        }

    @Test
    fun range_bothBoundsAreInclusive_andNullIsOpen() =
        runBlocking {
            seed()
            assertEquals(listOf("a2", "b1", "o1"), ids(EventQuery(fromMs = 1_500, toMs = 2_000)))
            assertEquals(listOf("a2", "b1"), ids(EventQuery(fromMs = 1_501, toMs = 2_000)))
            assertEquals(listOf("o1"), ids(EventQuery(fromMs = 1_500, toMs = 1_999)))
            assertEquals(listOf("b2"), ids(EventQuery(fromMs = 2_001)))
            assertEquals(listOf("a1"), ids(EventQuery(toMs = 1_000)))
            assertEquals(emptyList<String>(), ids(EventQuery(fromMs = 5_000)))
        }

    @Test
    fun trackerAndRange_combine() =
        runBlocking {
            seed()
            assertEquals(listOf("b1"), ids(EventQuery(setOf("b"), fromMs = 1_000, toMs = 2_000)))
            assertEquals(1, repo.historyCount(EventQuery(setOf("b"), 1_000, 2_000)).first())
        }

    @Test
    fun deletedTracker_hidesItsEvents() =
        runBlocking {
            seed()
            repo.deleteTracker("b")
            assertEquals(listOf("a2", "o1", "a1"), ids())
            assertEquals(3, repo.historyCount(EventQuery()).first())
            assertEquals(listOf("a2", "o1", "a1"), repo.historyIds(EventQuery()))
        }

    @Test
    fun limit_returnsTheFirstWindow() =
        runBlocking {
            seed()
            assertEquals(listOf("b2", "a2"), repo.history(EventQuery(), 2).first().map { it.id })
        }

    @Test
    fun historyIds_coverEveryMatchRegardlessOfWindow() =
        runBlocking {
            seed()
            assertEquals(listOf("b2", "a2", "b1", "a1"), repo.historyIds(EventQuery(setOf("a", "b"))))
        }

    @Test
    fun deleteEvents_tombstonesAllInOneGo_andTheyAreUnsynced() =
        runBlocking {
            seed()
            db.eventDao().markSynced(listOf("a1", "a2", "b1", "b2"))
            val before = refreshes.get()
            val changed = repo.deleteEvents(listOf("a1", "b2", "gone", "missing"))

            assertEquals(2, changed) // "gone" was already deleted, "missing" does not exist
            assertEquals(listOf("a2", "b1", "o1"), ids())
            val pushed = db.eventDao().unsynced().filter { it.deleted && it.id != "gone" }
            assertEquals(listOf("a1", "b2"), pushed.map { it.id }.sorted())
            assertTrue(pushed.all { it.updatedAt == clock.now().toEpochMilli() })
            assertEquals(before + 1, refreshes.get())
        }

    @Test
    fun deleteEvents_handlesMoreIdsThanOneChunk() =
        runBlocking {
            db.trackerDao().insert(tracker("a"))
            (1..1_200).forEach { db.eventDao().insert(event("e$it", "a", it.toLong())) }

            val selected = repo.historyIds(EventQuery())
            assertEquals(1_200, selected.size)
            assertEquals(1_200, repo.deleteEvents(selected))
            assertEquals(0, repo.historyCount(EventQuery()).first())
        }

    @Test
    fun deleteEvents_withNothing_changesNothingAndDoesNotRefresh() =
        runBlocking {
            seed()
            val before = refreshes.get()
            assertEquals(0, repo.deleteEvents(emptyList()))
            assertEquals(0, repo.deleteEvents(listOf("gone")))
            assertEquals(before, refreshes.get())
        }
}
