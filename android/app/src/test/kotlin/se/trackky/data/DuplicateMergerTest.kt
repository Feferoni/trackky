package se.trackky.data

import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import se.trackky.FakeClock
import java.time.Instant
import java.time.ZoneOffset

@RunWith(RobolectricTestRunner::class)
class DuplicateMergerTest {
    private lateinit var db: TrackkyDatabase
    private val clock = FakeClock(Instant.parse("2026-12-20T12:00:00Z"), ZoneOffset.UTC)
    private val now get() = clock.now().toEpochMilli()
    private val redirected = mutableListOf<Pair<String, String>>()
    private lateinit var merger: DuplicateMerger

    @Before
    fun setUp() {
        db = inMemoryDb(ApplicationProvider.getApplicationContext())
        merger = DuplicateMerger(db.syncDao(), clock) { from, to -> redirected += from to to }
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun t(
        id: String,
        name: String,
        createdAt: Long,
        archived: Boolean = false,
        deleted: Boolean = false,
    ) = tracker(id).copy(
        name = name,
        createdAt = createdAt,
        updatedAt = createdAt,
        archived = archived,
        deleted = deleted,
    )

    private suspend fun addEvents(
        trackerId: String,
        count: Int,
        prefix: String = trackerId,
        synced: Boolean = true,
    ) = repeat(count) { i ->
        db.eventDao().insert(event("$prefix-$i", trackerId, 1_000L + i, synced = synced))
    }

    private suspend fun live() = db.syncDao().liveTrackers()

    private suspend fun eventCount(id: String) = db.syncDao().eventCountAll(id)

    @Test
    fun realCase_fiveTrackers_endWithThree_andTheDuplicatesAreTombstones() =
        runBlocking {
            val old = Instant.parse("2026-12-01T09:00:00Z").toEpochMilli()
            val fresh = Instant.parse("2026-12-20T08:00:00Z").toEpochMilli()
            val dao = db.trackerDao()
            // Snus 77ab87a6 and Nicotine-free snus 42f131f2 are the user's own; 84ce6732 and 994611f9 came from the
            // second install (0 events); Test is archived and has its own name.
            dao.insert(t("77ab87a6", "Snus", old))
            dao.insert(t("42f131f2", "Nicotine-free snus", old))
            dao.insert(t("0e57-test", "Test", old + 1, archived = true))
            dao.insert(t("84ce6732", "Snus", fresh))
            dao.insert(t("994611f9", "Nicotine-free snus", fresh))
            addEvents("77ab87a6", 36)
            addEvents("42f131f2", 37)

            val merged = merger.run("req-1")

            assertEquals(
                setOf(MergedTracker("84ce6732", "77ab87a6", 0), MergedTracker("994611f9", "42f131f2", 0)),
                merged.toSet(),
            )
            assertEquals(listOf("42f131f2", "77ab87a6", "0e57-test").sorted(), live().map { it.id }.sorted())
            assertEquals(36, eventCount("77ab87a6"))
            assertEquals(37, eventCount("42f131f2"))
            val all = db.syncDao().allTrackers().associateBy { it.id }
            assertTrue(all.getValue("84ce6732").deleted && all.getValue("994611f9").deleted)
            assertTrue(all.getValue("0e57-test").archived && !all.getValue("0e57-test").deleted)
            // The kept trackers and the user's events are untouched.
            assertEquals(t("77ab87a6", "Snus", old), all.getValue("77ab87a6"))
            assertTrue(db.eventDao().unsynced().isEmpty())
            assertEquals(setOf("84ce6732" to "77ab87a6", "994611f9" to "42f131f2"), redirected.toSet())
        }

    @Test
    fun keeps_theEarliestCreatedAt_thenTheLowestId() =
        runBlocking {
            db.trackerDao().insert(t("c", "Tea", 10))
            db.trackerDao().insert(t("b", "tea", 10))
            db.trackerDao().insert(t("a", " TEA ", 20))
            val merged = merger.run()
            assertEquals(listOf("b"), live().map { it.id })
            assertEquals(setOf("c", "a"), merged.map { it.removedId }.toSet())
            assertTrue(merged.all { it.keptId == "b" })
        }

    @Test
    fun movesEveryEvent_bumpsUpdatedAt_andFlagsThemUnsynced_tombstoneIsNewerThanTheMove() =
        runBlocking {
            db.trackerDao().insert(t("keep", "Snus", 1))
            db.trackerDao().insert(t("dup", "Snus", 2))
            addEvents("dup", 2, synced = true)
            db.eventDao().insert(event("gone", "dup", 5_000, deleted = true, synced = true))
            val farFuture = now + 1_000_000
            db.syncDao().upsertEvent(event("future", "dup", 9, synced = true).copy(updatedAt = farFuture))

            val merged = merger.run()

            assertEquals(MergedTracker("dup", "keep", 4), merged.single())
            assertEquals(4, eventCount("keep"))
            assertEquals(0, eventCount("dup"))
            val moved = db.eventDao().unsynced()
            assertEquals(4, moved.size)
            assertTrue(moved.all { it.trackerId == "keep" && !it.synced })
            assertTrue(db.syncDao().event("gone")!!.deleted)
            val tombstone = db.syncDao().tracker("dup")!!
            assertTrue(tombstone.deleted)
            // The server tombstones a deleted tracker's events with the tombstone's updatedAt, so a moved event
            // must be strictly newer than that, or the move would lose against the cascade.
            assertTrue(moved.all { it.updatedAt > tombstone.updatedAt })
            assertTrue(tombstone.updatedAt >= now)
            assertEquals(farFuture + 1, db.syncDao().event("future")!!.updatedAt)
        }

    @Test
    fun archivedCounts_andTombstonesDont() =
        runBlocking {
            db.trackerDao().insert(t("a", "Snus", 1, archived = true))
            db.trackerDao().insert(t("b", "Snus", 2))
            db.trackerDao().insert(t("c", "Snus", 3, deleted = true))
            val merged = merger.run()
            assertEquals(listOf(MergedTracker("b", "a", 0)), merged)
            // The kept (older) one is the archived one: the rule is the same on every device.
            assertEquals(listOf("a"), live().map { it.id })
            assertEquals(3L, db.syncDao().tracker("c")!!.updatedAt)
        }

    @Test
    fun runningTwice_isANoOp() =
        runBlocking {
            db.trackerDao().insert(t("a", "Snus", 1))
            db.trackerDao().insert(t("b", "Snus", 2))
            addEvents("b", 3)
            assertEquals(1, merger.run().size)
            val trackers = db.syncDao().allTrackers()
            val events = db.eventDao().unsynced()
            redirected.clear()
            clock.set(Instant.parse("2026-12-21T12:00:00Z"))
            assertTrue(merger.run().isEmpty())
            assertEquals(trackers, db.syncDao().allTrackers())
            assertEquals(events, db.eventDao().unsynced())
            assertTrue(redirected.isEmpty())
        }

    @Test
    fun distinctNames_areLeftAlone() =
        runBlocking {
            db.trackerDao().insert(t("a", "Snus", 1))
            db.trackerDao().insert(t("b", "Snus 2", 2))
            val before = db.syncDao().allTrackers()
            assertTrue(merger.run().isEmpty())
            assertEquals(before, db.syncDao().allTrackers())
            assertFalse(db.syncDao().allTrackers().any { it.deleted })
        }

    @Test
    fun aFailingRedirect_doesNotStopTheMerge_whenWrappedInComposite() =
        runBlocking {
            db.trackerDao().insert(t("a", "Snus", 1))
            db.trackerDao().insert(t("b", "Snus", 2))
            val safe =
                DuplicateMerger(
                    db.syncDao(),
                    clock,
                    CompositeRedirects(
                        listOf(
                            TrackerRedirects { _, _ -> error("boom") },
                            TrackerRedirects { f, to -> redirected += f to to },
                        ),
                    ),
                )
            assertEquals(1, safe.run().size)
            assertEquals(listOf("b" to "a"), redirected)
        }
}
