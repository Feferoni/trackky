package se.trackky.diagnostics

import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import se.trackky.data.event
import se.trackky.data.inMemoryDb
import se.trackky.data.tracker

@RunWith(RobolectricTestRunner::class)
class DiagnosticsDataTest {
    @Test
    fun counts_andUnsyncedList() =
        runTest {
            val db = inMemoryDb(ApplicationProvider.getApplicationContext())
            db.trackerDao().insert(tracker("a"))
            db.trackerDao().insert(tracker("b"))
            val events = db.eventDao()
            events.insert(event("e1", "a", 1000, synced = true))
            events.insert(event("e2", "a", 2000))
            events.insert(event("e3", "b", 3000, deleted = true))
            val data = DiagnosticsData(db.trackerDao(), events)
            // Seeds are not applied by the plain in-memory builder, so only a and b exist.
            assertEquals(DbCounts(trackers = 2, events = 2, unsynced = 2), data.counts())
            assertEquals(listOf("e2", "e3"), data.unsynced().map { it.id })
            db.close()
        }
}
