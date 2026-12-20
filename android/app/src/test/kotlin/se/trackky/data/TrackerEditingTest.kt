package se.trackky.data

import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.flow.first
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
import java.time.ZoneId

@RunWith(RobolectricTestRunner::class)
class TrackerEditingTest {
    private lateinit var db: TrackkyDatabase
    private lateinit var clock: FakeClock
    private lateinit var repo: TrackkyRepository
    private var ids = 0
    private val blue = TrackerColors.palette[0]
    private val green = TrackerColors.palette[1]

    @Before
    fun setUp() {
        db = inMemoryDb(ApplicationProvider.getApplicationContext())
        clock = FakeClock(Instant.parse("2026-06-01T10:00:00Z"), ZoneId.of("UTC"))
        repo = TrackkyRepository(db.trackerDao(), db.eventDao(), clock) { "id-${ids++}" }
    }

    @After
    fun tearDown() {
        db.close()
    }

    private suspend fun create(name: String): Tracker =
        (repo.createTracker(name, "coffee", blue) as TrackerResult.Saved).tracker

    private suspend fun activeNames() = repo.trackers().first().map { it.name }

    private fun error(result: TrackerResult) = (result as TrackerResult.Invalid).error

    @Test
    fun create_trimsName_appendsLast_andStamps() =
        runBlocking {
            val a = create("  Coffee ")
            clock.set(Instant.parse("2026-06-02T10:00:00Z"))
            val b = create("Tea")
            assertEquals("Coffee", a.name)
            assertEquals(listOf(0, 1), listOf(a.sortOrder, b.sortOrder))
            assertEquals(Instant.parse("2026-06-02T10:00:00Z").toEpochMilli(), b.createdAt)
            assertEquals(b.createdAt, b.updatedAt)
            assertEquals(b, db.trackerDao().get(b.id))
            assertEquals(listOf("Coffee", "Tea"), activeNames())
        }

    @Test
    fun create_duplicateName_isRejected_ignoringCaseAndWhitespace() =
        runBlocking {
            create("Coffee")
            assertEquals(TrackerError.NAME_TAKEN, error(repo.createTracker(" coffee ", "coffee", blue)))
            assertEquals(1, db.trackerDao().count())
        }

    @Test
    fun create_invalidInput_isRejectedAndNothingStored() =
        runBlocking {
            assertEquals(TrackerError.NAME_EMPTY, error(repo.createTracker("  ", "coffee", blue)))
            assertEquals(TrackerError.NAME_TOO_LONG, error(repo.createTracker("a".repeat(65), "coffee", blue)))
            assertEquals(TrackerError.ICON_INVALID, error(repo.createTracker("A", "../x", blue)))
            assertEquals(TrackerError.COLOR_INVALID, error(repo.createTracker("A", "coffee", 7)))
            assertEquals(0, db.trackerDao().count())
        }

    @Test
    fun create_nameOfAnArchivedTracker_isRefused() =
        runBlocking {
            val old = create("Coffee")
            repo.setArchived(old.id, true)
            assertEquals(TrackerError.NAME_TAKEN, error(repo.createTracker("Coffee", "coffee", blue)))
            assertEquals(1, db.trackerDao().count())
        }

    @Test
    fun update_changesFieldsAndBumpsUpdatedAt_butNotCreatedAt() =
        runBlocking {
            val a = create("Coffee")
            clock.set(Instant.parse("2026-06-03T10:00:00Z"))
            val saved = (repo.updateTracker(a.id, "Espresso", "local_cafe", green) as TrackerResult.Saved).tracker
            assertEquals("Espresso", saved.name)
            assertEquals("local_cafe", saved.icon)
            assertEquals(green, saved.color)
            assertEquals(a.createdAt, saved.createdAt)
            assertEquals(clock.now().toEpochMilli(), saved.updatedAt)
            assertEquals(saved, db.trackerDao().get(a.id))
        }

    @Test
    fun update_keepingOwnName_isAllowed_butAnotherActiveName_isNot() =
        runBlocking {
            val a = create("Coffee")
            val b = create("Tea")
            assertTrue(repo.updateTracker(a.id, "coffee", "coffee", green) is TrackerResult.Saved)
            assertEquals(TrackerError.NAME_TAKEN, error(repo.updateTracker(b.id, "COFFEE", "coffee", blue)))
            assertEquals("Tea", db.trackerDao().get(b.id)!!.name)
        }

    @Test
    fun update_unknownTracker_isNotFound() =
        runBlocking {
            assertEquals(TrackerError.NOT_FOUND, error(repo.updateTracker("missing", "X", "coffee", blue)))
        }

    @Test
    fun archive_hidesFromActive_keepsRow_andBumpsUpdatedAt() =
        runBlocking {
            val a = create("Coffee")
            create("Tea")
            clock.set(Instant.parse("2026-06-04T10:00:00Z"))
            val archived = (repo.setArchived(a.id, true) as TrackerResult.Saved).tracker
            assertTrue(archived.archived)
            assertEquals(clock.now().toEpochMilli(), archived.updatedAt)
            assertEquals(listOf("Tea"), activeNames())
            assertEquals(listOf("Tea", "Coffee"), repo.allTrackers().first().map { it.name })
            // History stays: events of the archived tracker are untouched and the row still exists.
            assertEquals(a.id, db.trackerDao().get(a.id)!!.id)
        }

    @Test
    fun restore_putsTrackerLast_andBumpsUpdatedAt() =
        runBlocking {
            val a = create("Coffee")
            create("Tea")
            repo.setArchived(a.id, true)
            clock.set(Instant.parse("2026-06-05T10:00:00Z"))
            val restored = (repo.setArchived(a.id, false) as TrackerResult.Saved).tracker
            assertFalse(restored.archived)
            assertEquals(clock.now().toEpochMilli(), restored.updatedAt)
            assertEquals(listOf("Tea", "Coffee"), activeNames())
        }

    @Test
    fun restore_whenAnActiveTrackerHasTheName_isRejected() =
        runBlocking {
            val a = create("Coffee")
            repo.setArchived(a.id, true)
            // Only a sync can bring a live clash in; the editor refuses it (see archivedNamesCount below).
            db.trackerDao().insert(tracker("x").copy(name = "coffee"))
            assertEquals(TrackerError.NAME_TAKEN, error(repo.setArchived(a.id, false)))
            assertTrue(db.trackerDao().get(a.id)!!.archived)
        }

    @Test
    fun archivedNamesCount_deletedNamesDont_caseAndSpaceInsensitive() =
        runBlocking {
            val a = create("Snus")
            repo.setArchived(a.id, true)
            assertEquals(TrackerError.NAME_TAKEN, error(repo.createTracker("  SNUS ", "coffee", blue)))
            repo.deleteTracker(a.id)
            assertEquals("snus", (repo.createTracker("snus", "coffee", blue) as TrackerResult.Saved).tracker.name)
        }

    @Test
    fun setArchived_unknownTracker_isNotFound() =
        runBlocking {
            assertEquals(TrackerError.NOT_FOUND, error(repo.setArchived("missing", true)))
        }

    @Test
    fun reorder_persistsOrder_andOnlyBumpsRowsThatMoved() =
        runBlocking {
            val a = create("A")
            val b = create("B")
            val c = create("C")
            clock.set(Instant.parse("2026-06-06T10:00:00Z"))
            repo.reorderTrackers(listOf(a.id, c.id, b.id))
            assertEquals(listOf("A", "C", "B"), activeNames())
            assertEquals(a.updatedAt, db.trackerDao().get(a.id)!!.updatedAt)
            assertEquals(clock.now().toEpochMilli(), db.trackerDao().get(b.id)!!.updatedAt)
            assertEquals(clock.now().toEpochMilli(), db.trackerDao().get(c.id)!!.updatedAt)
        }

    @Test
    fun reorder_ignoresUnknownIds_andKeepsOmittedOnesAfter() =
        runBlocking {
            val a = create("A")
            val b = create("B")
            val c = create("C")
            repo.reorderTrackers(listOf(c.id, "ghost"))
            assertEquals(listOf("C", "A", "B"), activeNames())
            assertEquals(listOf(0, 1, 2), repo.trackers().first().map { it.sortOrder })
            assertEquals(
                setOf(a.id, b.id, c.id),
                repo
                    .trackers()
                    .first()
                    .map { it.id }
                    .toSet(),
            )
        }

    @Test
    fun dao_insertChecked_rejectsDuplicateActiveName_atTheDatabaseLayer() =
        runBlocking {
            val dao = db.trackerDao()
            assertEquals(null, dao.insertChecked(tracker("x").copy(name = "Same")))
            assertEquals(TrackerError.NAME_TAKEN, dao.insertChecked(tracker("y").copy(name = "same")))
            assertEquals(TrackerError.NAME_TAKEN, dao.insertChecked(tracker("z", archived = true).copy(name = "Same")))
            assertEquals(1, dao.count())
            dao.insert(tracker("z").copy(name = "Other"))
            assertEquals(TrackerError.NAME_TAKEN, dao.updateChecked(tracker("z").copy(name = "SAME")))
        }
}
