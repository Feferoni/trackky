package se.trackky.sync

import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import se.trackky.data.Event
import se.trackky.data.Tracker
import se.trackky.data.TrackkyDatabase
import se.trackky.data.event
import se.trackky.data.inMemoryDb
import se.trackky.data.tracker

/** The merge uses the server's rule: strictly newer `updatedAt` wins, a tie keeps the local row. */
@RunWith(RobolectricTestRunner::class)
class SyncDaoTest {
    private lateinit var db: TrackkyDatabase

    @Before
    fun setUp() {
        db = inMemoryDb(ApplicationProvider.getApplicationContext())
    }

    @After
    fun tearDown() = db.close()

    private val dao get() = db.syncDao()

    private fun t(
        id: String,
        updatedAt: Long,
        name: String = "n",
        createdAt: Long = 1,
    ) = tracker(id).copy(name = name, updatedAt = updatedAt, createdAt = createdAt)

    private fun e(
        id: String,
        updatedAt: Long,
        deleted: Boolean = false,
        synced: Boolean = false,
    ): Event = event(id, "t1", 5_000, deleted = deleted, synced = synced).copy(updatedAt = updatedAt)

    @Test
    fun newRows_areInserted_eventsAsSynced() =
        runBlocking {
            val result = dao.merge(listOf(t("t1", 10)), listOf(e("e1", 10)))
            assertEquals(1, result.trackersChanged)
            assertEquals(1, result.eventsChanged)
            assertTrue(db.eventDao().get("e1")!!.synced)
        }

    @Test
    fun strictlyNewerIncomingRow_replacesLocal_keepingCreatedAt() =
        runBlocking {
            db.trackerDao().insert(t("t1", updatedAt = 10, name = "old", createdAt = 5))
            db.eventDao().insert(e("e1", updatedAt = 10))
            val result =
                dao.merge(
                    listOf(t("t1", updatedAt = 11, name = "new", createdAt = 99)),
                    listOf(e("e1", updatedAt = 11, deleted = true)),
                )
            assertEquals(1, result.trackersChanged)
            assertEquals(1, result.eventsChanged)
            assertEquals("new", db.trackerDao().get("t1")!!.name)
            assertEquals(5, db.trackerDao().get("t1")!!.createdAt)
            val stored = db.eventDao().get("e1")!!
            assertTrue(stored.deleted)
            assertTrue(stored.synced)
            assertEquals(5_000, stored.createdAt)
        }

    @Test
    fun tie_keepsTheLocalRow() =
        runBlocking {
            db.trackerDao().insert(t("t1", updatedAt = 10, name = "local"))
            db.eventDao().insert(e("e1", updatedAt = 10))
            val result =
                dao.merge(
                    listOf(t("t1", updatedAt = 10, name = "remote")),
                    listOf(e("e1", 10, deleted = true)),
                )
            assertFalse(result.changed)
            assertEquals("local", db.trackerDao().get("t1")!!.name)
            assertFalse(db.eventDao().get("e1")!!.deleted)
            assertFalse(db.eventDao().get("e1")!!.synced)
        }

    @Test
    fun olderIncomingRow_isIgnored_andALocalUnsyncedEditSurvives() =
        runBlocking {
            db.trackerDao().insert(t("t1", updatedAt = 20, name = "local"))
            db.eventDao().insert(e("e1", updatedAt = 20, deleted = true))
            val result = dao.merge(listOf(t("t1", 19, name = "remote")), listOf(e("e1", 19)))
            assertFalse(result.changed)
            assertEquals("local", db.trackerDao().get("t1")!!.name)
            assertTrue(db.eventDao().get("e1")!!.deleted)
            assertFalse(db.eventDao().get("e1")!!.synced)
        }

    @Test
    fun aNewerRemoteUpdate_canUndeleteAnEvent() =
        runBlocking {
            db.trackerDao().insert(t("t1", 1))
            db.eventDao().insert(e("e1", updatedAt = 10, deleted = true, synced = true))
            dao.merge(emptyList(), listOf(e("e1", updatedAt = 11, deleted = false)))
            assertFalse(db.eventDao().get("e1")!!.deleted)
        }

    @Test
    fun eventForAnUnknownTracker_isSkippedAndCounted() =
        runBlocking {
            val result = dao.merge(emptyList(), listOf(e("e1", 10)))
            assertEquals(1, result.eventsSkipped)
            assertNull(db.eventDao().get("e1"))
        }

    @Test
    fun trackerAndItsEventsMergeTogether_evenWithEventsListedFirstInTheDb() =
        runBlocking {
            val result = dao.merge(listOf(t("t1", 5)), listOf(e("e1", 5), e("e2", 6)))
            assertEquals(2, result.eventsChanged)
            assertEquals(0, result.eventsSkipped)
        }

    @Test
    fun markPushed_onlyMarksEventsThatStayedTheSame() =
        runBlocking {
            db.trackerDao().insert(t("t1", 1))
            val sent = e("e1", updatedAt = 10)
            db.eventDao().insert(sent)
            db.eventDao().markDeleted("e1", 11)
            dao.markPushed(listOf(sent))
            assertFalse(db.eventDao().get("e1")!!.synced)
            dao.markPushed(listOf(db.eventDao().get("e1")!!))
            assertTrue(db.eventDao().get("e1")!!.synced)
        }

    @Test
    fun allTrackers_includesArchivedOnes() =
        runBlocking {
            db.trackerDao().insert(tracker("a", archived = true))
            db.trackerDao().insert(tracker("b"))
            assertEquals(listOf("a", "b"), dao.allTrackers().map(Tracker::id).sorted())
        }

    private fun dead(
        id: String,
        updatedAt: Long,
    ) = t(id, updatedAt).copy(deleted = true)

    @Test
    fun pulledTombstone_wipesTheTrackerAndItsEvents_evenWhenLocalIsNewer() =
        runBlocking {
            db.trackerDao().insert(t("t1", updatedAt = 50))
            db.trackerDao().insert(t("t2", updatedAt = 1))
            db.eventDao().insert(e("e1", 50))
            db.eventDao().insert(e("e2", 51, deleted = true))
            db.eventDao().insert(event("e3", "t2", 1))
            val result = dao.merge(listOf(dead("t1", 10)), listOf(e("e1", 99)))
            assertEquals(listOf(se.trackky.data.WipedTracker("t1", 2)), result.wiped)
            assertTrue(result.changed)
            assertNull(dao.tracker("t1"))
            assertNull(db.eventDao().get("e1"))
            assertNull(db.eventDao().get("e2"))
            assertEquals("e3", db.eventDao().get("e3")!!.id)
        }

    @Test
    fun pulledTombstone_forAnUnknownTracker_storesNothing() =
        runBlocking {
            val result = dao.merge(listOf(dead("t9", 10)), listOf(e("e9", 10).copy(trackerId = "t9")))
            assertFalse(result.changed)
            assertNull(dao.tracker("t9"))
            assertEquals(0, result.eventsSkipped)
        }

    @Test
    fun aLiveRowForATombstonedTracker_neverRecreatesIt_evenLaterInTheSameBatch() =
        runBlocking {
            dao.merge(listOf(dead("t1", 5), t("t1", 9)), listOf(e("e1", 9)))
            assertNull(dao.tracker("t1"))
            assertNull(db.eventDao().get("e1"))
        }

    @Test
    fun localTombstone_isNotUndoneByAPulledLiveRow_butMovesPastIt() =
        runBlocking {
            db.trackerDao().insert(t("t1", updatedAt = 10).copy(deleted = true))
            val result = dao.merge(listOf(t("t1", updatedAt = 30, name = "remote")), listOf(e("e1", 30)))
            assertFalse(result.changed)
            val stored = dao.tracker("t1")!!
            assertTrue(stored.deleted)
            assertEquals(31, stored.updatedAt)
            assertNull(db.eventDao().get("e1"))
        }

    @Test
    fun purgeTombstones_onlyTouchesAcknowledgedTombstones() =
        runBlocking {
            db.trackerDao().insert(t("t1", 1).copy(deleted = true))
            db.trackerDao().insert(t("t2", 1))
            db.eventDao().insert(e("e1", 1))
            val purged = dao.purgeTombstones(listOf("t1", "t2", "nope"))
            assertEquals(listOf(se.trackky.data.WipedTracker("t1", 1)), purged)
            assertNull(dao.tracker("t1"))
            assertNull(db.eventDao().get("e1"))
            assertEquals("t2", dao.tracker("t2")!!.id)
        }
}
