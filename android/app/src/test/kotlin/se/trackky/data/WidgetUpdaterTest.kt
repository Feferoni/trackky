package se.trackky.data

import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import se.trackky.FakeClock
import java.time.Instant
import java.time.ZoneId

@RunWith(RobolectricTestRunner::class)
class WidgetUpdaterTest {
    private lateinit var db: TrackkyDatabase
    private lateinit var repo: TrackkyRepository
    private var refreshes = 0
    private var ids = 0

    @Before
    fun setUp() {
        db = inMemoryDb(ApplicationProvider.getApplicationContext())
        val clock = FakeClock(Instant.parse("2026-06-01T10:00:00Z"), ZoneId.of("UTC"))
        repo = TrackkyRepository(db.trackerDao(), db.eventDao(), clock, { refreshes++ }) { "id-${ids++}" }
        runBlocking { db.trackerDao().insert(tracker("t")) }
    }

    @After
    fun tearDown() = db.close()

    @Test
    fun everyWrite_refreshes_andFailedOrNoOpWritesDoNot() =
        runBlocking {
            val e = repo.logEvent("t", EventSource.APP)
            assertEquals(1, refreshes)
            repo.undoLast("t")
            assertEquals(2, refreshes)
            val e2 = repo.logEvent("t", EventSource.TILE)
            repo.deleteEvent(e2.id)
            assertEquals(4, refreshes)
            repo.createTracker("Other", "eco", 0xFF1E88E5.toInt())
            repo.updateTracker("t", "Renamed", "eco", 0xFF1E88E5.toInt())
            repo.setArchived("t", true)
            repo.reorderTrackers(listOf("t"))
            assertEquals(8, refreshes)

            val before = refreshes
            assertThrows(
                IllegalArgumentException::class.java,
            ) { runBlocking { repo.logEvent("missing", EventSource.APP) } }
            repo.deleteEvent(e.id) // already undone
            repo.createTracker("", "eco", 0xFF1E88E5.toInt()) // invalid
            assertEquals(before, refreshes)
        }
}

class CompositeUpdaterTest {
    @Test
    fun callsEveryUpdater_evenWhenOneThrows() {
        var calls = 0
        CompositeUpdater(
            listOf(
                WidgetUpdater { throw IllegalStateException("boom") },
                WidgetUpdater { calls++ },
                WidgetUpdater { calls++ },
            ),
        ).refresh()
        assertEquals(2, calls)
    }
}
