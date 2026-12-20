package se.trackky.sync

import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Moving from the debug app to the release app (backlog/docs/android-release.md): a brand new database plus one
 * full pull from the server must bring back trackers (order, archived and deleted state) and events.
 */
@RunWith(RobolectricTestRunner::class)
class RestoreFromServerTest {
    private lateinit var h: SyncHarness

    @Before
    fun setUp() {
        h = SyncHarness(ApplicationProvider.getApplicationContext())
    }

    @After
    fun tearDown() {
        h.close()
    }

    private fun tracker(
        id: String,
        order: Int,
        archived: Boolean = false,
        deleted: Boolean = false,
        updatedAt: String = "2026-12-10T09:00:00.000Z",
    ) = WireTracker(
        id,
        "name-$id",
        "coffee",
        "#6D4C41",
        order,
        archived,
        deleted,
        "2026-12-02T09:00:00.000Z",
        updatedAt,
        "dev-1",
    )

    @Test
    fun aFreshDatabaseAndAFullPull_restoreTrackersAndEvents() {
        runBlocking { assertEquals(0, h.db.trackerDao().count()) }
        h.enqueueSync(
            cursor = "p1",
            hasMore = true,
            trackers =
                listOf(
                    tracker("t-third", 2),
                    tracker("t-first", 0),
                    tracker("t-hidden", 5, archived = true),
                    tracker("t-gone", 1, deleted = true),
                ),
            events =
                listOf(
                    wireEvent("e1", "t-first"),
                    wireEvent("e2", "t-first"),
                    wireEvent("e3", "t-third"),
                    wireEvent("e-removed", "t-third", deleted = true),
                    wireEvent("e-of-hidden", "t-hidden"),
                ),
        )
        // The second page carries the rest, as the server pages by 5000 rows.
        h.enqueueSync(cursor = "p2", events = listOf(wireEvent("e4", "t-first")))

        val result = runBlocking { h.engine.run() } as SyncResult.Success

        assertEquals(6, result.pulledEvents)
        assertEquals(listOf(null, "p1"), List(2) { h.takeSync().since })
        assertEquals("p2", h.prefs.state.value.cursor)
        runBlocking {
            // Active trackers come back in the saved order; the tombstoned one is not restored at all.
            assertEquals(
                listOf("t-first", "t-third"),
                h.db
                    .trackerDao()
                    .active()
                    .map { it.id },
            )
            val hidden = h.db.trackerDao().get("t-hidden")
            assertNotNull(hidden)
            assertTrue(hidden!!.archived)
            assertEquals(5, hidden.sortOrder)
            assertNull(h.db.syncDao().tracker("t-gone"))
            assertEquals(3, h.db.eventDao().countForTracker("t-first"))
            assertNotNull(h.db.eventDao().get("e-of-hidden"))
            assertTrue(
                h.db
                    .eventDao()
                    .get("e-removed")!!
                    .deleted,
            )
            // Everything pulled counts as synced: the new app does not push it back.
            assertTrue(
                h.db
                    .eventDao()
                    .unsynced()
                    .isEmpty(),
            )
        }
    }
}
