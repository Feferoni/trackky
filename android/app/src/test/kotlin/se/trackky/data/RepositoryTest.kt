package se.trackky.data

import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import se.trackky.FakeClock
import java.time.Instant
import java.time.ZoneId

@RunWith(RobolectricTestRunner::class)
class RepositoryTest {
    private val stockholm = ZoneId.of("Europe/Stockholm")
    private lateinit var db: TrackkyDatabase
    private lateinit var clock: FakeClock
    private lateinit var repo: TrackkyRepository
    private var idCounter = 0

    @Before
    fun setUp() {
        db = inMemoryDb(ApplicationProvider.getApplicationContext())
        clock = FakeClock(Instant.parse("2026-06-01T10:00:00Z"), stockholm)
        repo = TrackkyRepository(db.trackerDao(), db.eventDao(), clock) { "id-${idCounter++}" }
        runBlocking { db.trackerDao().insert(tracker("t")) }
    }

    @After
    fun tearDown() {
        db.close()
    }

    private suspend fun today(id: String = "t") = repo.todayCount(id).first()

    @Test
    fun logEvent_storesInstantOffsetSourceAndUnsyncedFlags() =
        runBlocking {
            val e = repo.logEvent("t", EventSource.WIDGET)
            assertEquals(clock.now().toEpochMilli(), e.timestampUtc)
            assertEquals(120, e.utcOffsetMinutes) // CEST
            assertEquals("widget", e.source)
            assertFalse(e.deleted)
            assertFalse(e.synced)
            assertEquals(e.createdAt, e.updatedAt)
            assertEquals(e, db.eventDao().get(e.id))
        }

    @Test
    fun logEvent_inWinter_usesWinterOffset() =
        runBlocking {
            clock.set(Instant.parse("2026-01-15T10:00:00Z"))
            assertEquals(60, repo.logEvent("t", EventSource.APP).utcOffsetMinutes)
        }

    @Test
    fun logEvent_unknownTracker_failsAndWritesNothing() {
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking { repo.logEvent("nope", EventSource.APP) }
        }
        assertTrue(runBlocking { db.eventDao().unsynced() }.isEmpty())
    }

    @Test
    fun logEvent_twiceAtSameInstant_createsTwoEvents() =
        runBlocking {
            val a = repo.logEvent("t", EventSource.APP)
            val b = repo.logEvent("t", EventSource.TILE)
            assertNotEquals(a.id, b.id)
            assertEquals(2, today())
        }

    @Test
    fun undoLast_removesNewestOnly_andFlagsForSync() =
        runBlocking {
            repo.logEvent("t", EventSource.APP)
            clock.set(Instant.parse("2026-06-01T11:00:00Z"))
            val second = repo.logEvent("t", EventSource.APP)
            clock.set(Instant.parse("2026-06-01T12:00:00Z"))
            val undone = repo.undoLast("t")!!
            assertEquals(second.id, undone.id)
            assertTrue(undone.deleted)
            assertEquals(clock.now().toEpochMilli(), undone.updatedAt)
            assertEquals(1, today())
            assertTrue(db.eventDao().get(second.id)!!.deleted)
            assertFalse(db.eventDao().get(second.id)!!.synced)
        }

    @Test
    fun undoLast_repeated_walksBackThenReturnsNull() =
        runBlocking {
            repo.logEvent("t", EventSource.APP)
            assertEquals(1, today())
            assertEquals(false, repo.undoLast("t") == null)
            assertNull(repo.undoLast("t"))
            assertEquals(0, today())
        }

    @Test
    fun undoLast_unknownTrackerOrEmpty_returnsNull() =
        runBlocking {
            assertNull(repo.undoLast("t"))
            assertNull(repo.undoLast("nope"))
        }

    @Test
    fun todayCount_isPerTracker() =
        runBlocking {
            db.trackerDao().insert(tracker("u"))
            repo.logEvent("t", EventSource.APP)
            repo.logEvent("u", EventSource.APP)
            repo.logEvent("u", EventSource.APP)
            assertEquals(1, today("t"))
            assertEquals(2, today("u"))
        }

    @Test
    fun todayCount_localMidnightBoundary() =
        runBlocking {
            // 23:59:59 on June 1 local (CEST = UTC+2) and 00:00:00 on June 2.
            clock.set(Instant.parse("2026-06-01T21:59:59Z"))
            repo.logEvent("t", EventSource.APP)
            clock.set(Instant.parse("2026-06-01T22:00:00Z"))
            repo.logEvent("t", EventSource.APP)
            assertEquals(1, today()) // now is June 2 local
            clock.set(Instant.parse("2026-06-01T21:59:59Z"))
            assertEquals(1, today()) // viewed on June 1 local
        }

    @Test
    fun todayCount_springForwardDay_has23Hours() =
        runBlocking {
            // 2027-03-28: Stockholm jumps 02:00 -> 03:00. 00:30 local is +01:00, 23:30 local is +02:00.
            clock.set(Instant.parse("2027-03-27T23:30:00Z")) // 00:30 CET
            repo.logEvent("t", EventSource.APP)
            clock.set(Instant.parse("2027-03-28T21:30:00Z")) // 23:30 CEST
            repo.logEvent("t", EventSource.APP)
            clock.set(Instant.parse("2027-03-27T22:59:59Z")) // 23:59:59 CET the day before
            repo.logEvent("t", EventSource.APP)
            clock.set(Instant.parse("2027-03-28T22:00:00Z")) // 00:00 CEST the day after
            repo.logEvent("t", EventSource.APP)
            clock.set(Instant.parse("2027-03-28T12:00:00Z"))
            assertEquals(2, today())
        }

    @Test
    fun todayCount_fallBackDay_has25Hours() =
        runBlocking {
            // 2026-10-25: Stockholm goes 03:00 CEST -> 02:00 CET; both 02:30s exist.
            clock.set(Instant.parse("2026-10-24T22:00:00Z")) // 00:00 CEST, start of day
            repo.logEvent("t", EventSource.APP)
            clock.set(Instant.parse("2026-10-25T00:30:00Z")) // 02:30 CEST
            repo.logEvent("t", EventSource.APP)
            clock.set(Instant.parse("2026-10-25T01:30:00Z")) // 02:30 CET (second one)
            repo.logEvent("t", EventSource.APP)
            clock.set(Instant.parse("2026-10-25T22:59:59Z")) // 23:59:59 CET, end of day
            repo.logEvent("t", EventSource.APP)
            clock.set(Instant.parse("2026-10-24T21:59:59Z")) // 23:59:59 CEST the day before
            repo.logEvent("t", EventSource.APP)
            clock.set(Instant.parse("2026-10-25T23:00:00Z")) // 00:00 CET the day after
            repo.logEvent("t", EventSource.APP)
            clock.set(Instant.parse("2026-10-25T12:00:00Z"))
            assertEquals(4, today())
        }

    @Test
    fun todayCount_usesStoredOffset_notTheCurrentZone() =
        runBlocking {
            // Logged in New York (UTC-4): 2026-06-01T03:00Z is still May 31 22:00 there.
            clock.setZone(ZoneId.of("America/New_York"))
            clock.set(Instant.parse("2026-06-01T03:00:00Z"))
            repo.logEvent("t", EventSource.APP)
            // Back home it is June 1 05:00 in Stockholm, but the event belongs to May 31.
            clock.setZone(stockholm)
            assertEquals(0, today())
            // The event counts on May 31 when viewed from Stockholm on the 31st.
            clock.set(Instant.parse("2026-05-31T20:00:00Z"))
            assertEquals(1, today())
        }

    @Test
    fun todayCount_followsDeviceZoneChange() =
        runBlocking {
            clock.set(Instant.parse("2026-06-01T22:30:00Z")) // June 2 00:30 Stockholm
            repo.logEvent("t", EventSource.APP)
            assertEquals(1, today())
            clock.setZone(ZoneId.of("UTC")) // now "today" is June 1; stored offset is +02:00 -> June 2
            assertEquals(0, today())
        }

    @Test
    fun trackers_emitsActiveOnly() =
        runBlocking {
            db.trackerDao().insert(tracker("old", archived = true))
            assertEquals(listOf("t"), repo.trackers().first().map { it.id })
        }

    @Test
    fun deleteEvent_softDeletesThatEventOnly_andFlagsForSync() =
        runBlocking {
            val first = repo.logEvent("t", EventSource.APP)
            clock.set(Instant.parse("2026-06-01T11:00:00Z"))
            val second = repo.logEvent("t", EventSource.APP)
            clock.set(Instant.parse("2026-06-01T12:00:00Z"))
            val deleted = repo.deleteEvent(first.id)!!
            assertTrue(deleted.deleted)
            assertEquals(clock.now().toEpochMilli(), deleted.updatedAt)
            assertTrue(db.eventDao().get(first.id)!!.deleted)
            assertFalse(db.eventDao().get(first.id)!!.synced)
            assertFalse(db.eventDao().get(second.id)!!.deleted)
            assertEquals(1, today())
        }

    @Test
    fun deleteEvent_unknownOrAlreadyDeleted_returnsNull() =
        runBlocking {
            val e = repo.logEvent("t", EventSource.APP)
            assertNull(repo.deleteEvent("nope"))
            assertEquals(e.id, repo.deleteEvent(e.id)!!.id)
            assertNull(repo.deleteEvent(e.id))
            assertEquals(0, today())
        }

    @Test
    fun todayEvents_newestFirst_excludesDeletedAndYesterday_andRollsOver() =
        runBlocking {
            clock.set(Instant.parse("2026-06-01T21:00:00Z")) // 23:00 June 1 local
            val late = repo.logEvent("t", EventSource.APP)
            clock.set(Instant.parse("2026-06-01T08:00:00Z"))
            val early = repo.logEvent("t", EventSource.APP)
            val gone = repo.logEvent("t", EventSource.APP)
            repo.deleteEvent(gone.id)
            clock.set(Instant.parse("2026-06-01T21:30:00Z"))
            assertEquals(listOf(late.id, early.id), repo.todayEvents().first().map { it.id })
            clock.set(Instant.parse("2026-06-01T22:30:00Z")) // June 2 local
            assertEquals(emptyList<String>(), repo.todayEvents().first().map { it.id })
        }
}
