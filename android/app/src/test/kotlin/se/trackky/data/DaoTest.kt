package se.trackky.data

import android.database.sqlite.SQLiteConstraintException
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.time.LocalDate
import java.time.ZoneOffset

@RunWith(RobolectricTestRunner::class)
class DaoTest {
    private lateinit var db: TrackkyDatabase

    @Before
    fun setUp() {
        db = inMemoryDb(ApplicationProvider.getApplicationContext())
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun epochMs(date: String) =
        LocalDate
            .parse(date)
            .atStartOfDay()
            .toInstant(ZoneOffset.UTC)
            .toEpochMilli()

    @Test
    fun observeActive_ordersBySortOrder_andHidesArchived() =
        runBlocking {
            db.trackerDao().insert(tracker("b", sortOrder = 2))
            db.trackerDao().insert(tracker("a", sortOrder = 1))
            db.trackerDao().insert(tracker("c", sortOrder = 0, archived = true))
            assertEquals(
                listOf("a", "b"),
                db
                    .trackerDao()
                    .observeActive()
                    .first()
                    .map { it.id },
            )
        }

    @Test
    fun insertTracker_duplicateId_isRejected() =
        runBlocking {
            db.trackerDao().insert(tracker("a"))
            assertThrows(SQLiteConstraintException::class.java) { runBlocking { db.trackerDao().insert(tracker("a")) } }
            assertEquals(1, db.trackerDao().count())
        }

    @Test
    fun insertEvent_unknownTracker_isRejectedByForeignKey() {
        assertThrows(SQLiteConstraintException::class.java) {
            runBlocking { db.eventDao().insert(event("e1", "missing", 1000)) }
        }
    }

    @Test
    fun insertEvent_duplicateId_isRejected_andKeepsOriginal() =
        runBlocking {
            db.trackerDao().insert(tracker("t"))
            db.eventDao().insert(event("e1", "t", 1000))
            assertThrows(SQLiteConstraintException::class.java) {
                runBlocking { db.eventDao().insert(event("e1", "t", 9999)) }
            }
            assertEquals(1000L, db.eventDao().get("e1")?.timestampUtc)
        }

    @Test
    fun latestLive_picksNewest_ignoresDeleted_andScopesToTracker() =
        runBlocking {
            db.trackerDao().insert(tracker("t"))
            db.trackerDao().insert(tracker("u"))
            db.eventDao().insert(event("old", "t", 1000))
            db.eventDao().insert(event("new", "t", 3000))
            db.eventDao().insert(event("gone", "t", 5000, deleted = true))
            db.eventDao().insert(event("other", "u", 9000))
            assertEquals("new", db.eventDao().latestLive("t")?.id)
            assertNull(db.eventDao().latestLive("nobody"))
        }

    @Test
    fun latestLive_sameTimestamp_breaksTieByCreatedAt() =
        runBlocking {
            db.trackerDao().insert(tracker("t"))
            db.eventDao().insert(event("a", "t", 1000, createdAt = 1))
            db.eventDao().insert(event("b", "t", 1000, createdAt = 2))
            assertEquals("b", db.eventDao().latestLive("t")?.id)
        }

    @Test
    fun markDeleted_softDeletes_flagsUnsynced_andBumpsUpdatedAt() =
        runBlocking {
            db.trackerDao().insert(tracker("t"))
            db.eventDao().insert(event("e", "t", 1000, synced = true))
            assertEquals(1, db.eventDao().markDeleted("e", now = 5000))
            val e = assertNotNull(db.eventDao().get("e")).let { db.eventDao().get("e")!! }
            assertTrue(e.deleted)
            assertEquals(false, e.synced)
            assertEquals(5000L, e.updatedAt)
            assertEquals(0, db.eventDao().markDeleted("missing", now = 5000))
        }

    @Test
    fun unsynced_andMarkSynced() =
        runBlocking {
            db.trackerDao().insert(tracker("t"))
            db.eventDao().insert(event("a", "t", 1000, createdAt = 1))
            db.eventDao().insert(event("b", "t", 2000, createdAt = 2, synced = true))
            assertEquals(listOf("a"), db.eventDao().unsynced().map { it.id })
            db.eventDao().markSynced(listOf("a"))
            assertTrue(db.eventDao().unsynced().isEmpty())
        }

    @Test
    fun countInLocalRange_usesEachEventsOwnOffset() =
        runBlocking {
            db.trackerDao().insert(tracker("t"))
            val from = epochMs("2026-06-01")
            val to = epochMs("2026-06-02")
            // 2026-06-01T23:30 local at +02:00 -> 21:30Z: inside.
            db.eventDao().insert(event("in", "t", from + 21 * H + 30 * M, offsetMinutes = 120))
            // Same UTC instant range but local time is already June 2 (+05:00): outside.
            db.eventDao().insert(event("late", "t", from + 21 * H + 30 * M, offsetMinutes = 300))
            // 2026-06-01T00:00 local exactly at -05:00 -> 05:00Z: inside (inclusive lower bound).
            db.eventDao().insert(event("start", "t", from + 5 * H, offsetMinutes = -300))
            // Deleted events never count.
            db.eventDao().insert(event("del", "t", from + 12 * H, deleted = true))
            // Other tracker never counts.
            db.trackerDao().insert(tracker("u"))
            db.eventDao().insert(event("x", "u", from + 12 * H))
            assertEquals(2, db.eventDao().observeCountInLocalRange("t", from, to).first())
        }

    @Test
    fun countInLocalRange_upperBoundIsExclusive() =
        runBlocking {
            db.trackerDao().insert(tracker("t"))
            val from = epochMs("2026-06-01")
            val to = epochMs("2026-06-02")
            db.eventDao().insert(event("edge", "t", to))
            db.eventDao().insert(event("last", "t", to - 1))
            assertEquals(1, db.eventDao().observeCountInLocalRange("t", from, to).first())
        }

    @Test
    fun eventsInLocalRange_returnsLiveEventsOfAllTrackers_newestFirst_withOwnOffsets() =
        runBlocking {
            db.trackerDao().insert(tracker("t"))
            db.trackerDao().insert(tracker("u"))
            val from = epochMs("2026-06-01")
            val to = epochMs("2026-06-02")
            db.eventDao().insert(event("old", "t", from + 1 * H))
            db.eventDao().insert(event("new", "u", from + 20 * H))
            db.eventDao().insert(event("tieA", "t", from + 10 * H, createdAt = 1))
            db.eventDao().insert(event("tieB", "t", from + 10 * H, createdAt = 2))
            db.eventDao().insert(event("del", "t", from + 12 * H, deleted = true))
            db.eventDao().insert(event("tomorrowLocal", "t", from + 21 * H + 30 * M, offsetMinutes = 300))
            db.eventDao().insert(event("edge", "t", to))
            val ids =
                db
                    .eventDao()
                    .observeEventsInLocalRange(from, to)
                    .first()
                    .map { it.id }
            assertEquals(listOf("new", "tieB", "tieA", "old"), ids)
        }

    private companion object {
        const val H = 3_600_000L
        const val M = 60_000L
    }
}
