package se.trackky.tile

import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import se.trackky.FakeClock
import se.trackky.data.EventSource
import se.trackky.icons.TrackerIcons
import se.trackky.ui.main.FakeTrackkyData
import se.trackky.ui.main.testTracker
import java.time.Instant
import java.time.ZoneId

class TileActionHandlerTest {
    private val clock = FakeClock(Instant.parse("2026-06-01T10:00:00Z"), ZoneId.of("UTC"))
    private val data = FakeTrackkyData(clock, listOf(testTracker("a", "Coffee"), testTracker("b", "Tea", 1)))
    private val slots = InMemoryTileSlotStore(mapOf(0 to "a"))
    private val handler = TileActionHandler(data, slots, clock)

    @Test
    fun unmappedSlot_isUnavailable_andTapLogsNothing() =
        runTest {
            assertEquals(TileModel.Unavailable, handler.model(1))
            assertEquals(TileModel.Unavailable, handler.onTap(1))
            assertTrue(data.events.value.isEmpty())
        }

    @Test
    fun invalidSlot_isUnavailable() =
        runTest {
            assertEquals(TileModel.Unavailable, handler.model(7))
        }

    @Test
    fun tap_logsWithTileSource_andReturnsNewCount() =
        runTest {
            val model = handler.onTap(0) as TileModel.Active
            assertEquals("Coffee", model.name)
            assertEquals(1, model.count)
            assertEquals(TrackerIcons.drawableFor("eco"), model.iconRes)
            assertEquals(listOf(EventSource.TILE.wireName), data.events.value.map { it.source })
        }

    @Test
    fun repeatDeliveryWithinDebounce_logsOnce_thenLogsAgainLater() =
        runTest {
            handler.onTap(0)
            clock.set(clock.now().plusMillis(TileActionHandler.DEBOUNCE_MS - 1))
            assertEquals(1, (handler.onTap(0) as TileModel.Active).count)
            clock.set(clock.now().plusMillis(TileActionHandler.DEBOUNCE_MS))
            assertEquals(2, (handler.onTap(0) as TileModel.Active).count)
        }

    @Test
    fun archivedOrMissingTracker_isUnavailable() =
        runTest {
            data.setArchived("a", true)
            assertEquals(TileModel.Unavailable, handler.onTap(0))
            slots.set(2, "gone")
            assertEquals(TileModel.Unavailable, handler.model(2))
            assertTrue(data.events.value.isEmpty())
        }

    @Test
    fun countOnlyIncludesToday_andResetsAfterMidnight() =
        runTest {
            handler.onTap(0)
            assertEquals(1, (handler.model(0) as TileModel.Active).count)
            clock.set(Instant.parse("2026-06-02T00:00:00Z"))
            assertEquals(0, (handler.model(0) as TileModel.Active).count)
        }

    @Test
    fun otherTrackersAreNotCounted() =
        runTest {
            slots.set(1, "b")
            handler.onTap(0)
            assertEquals(0, (handler.model(1) as TileModel.Active).count)
        }
}

class TileSlotStoreTest {
    @Test
    fun inMemory_setClearAndIgnoreInvalidSlots() =
        runBlocking {
            val store = InMemoryTileSlotStore()
            store.set(0, "a")
            store.set(2, "c")
            store.set(3, "x")
            store.set(-1, "x")
            assertEquals(mapOf(0 to "a", 2 to "c"), store.mapping().first())
            store.set(0, null)
            assertNull(store.trackerFor(0))
            assertEquals("c", store.trackerFor(2))
        }
}

@RunWith(RobolectricTestRunner::class)
class DataStoreTileSlotStoreTest {
    private lateinit var store: DataStoreTileSlotStore

    @Before
    fun setUp() {
        store = DataStoreTileSlotStore(ApplicationProvider.getApplicationContext<android.content.Context>())
    }

    @After
    fun tearDown() = runBlocking { TileSlots.all.forEach { store.set(it, null) } }

    @Test
    fun persistsMapping_andClears() =
        runBlocking {
            assertNull(store.trackerFor(1))
            store.set(1, "t1")
            store.set(7, "ignored")
            assertEquals("t1", store.trackerFor(1))
            assertNull(store.trackerFor(7))
            store.set(1, null)
            assertNull(store.trackerFor(1))
        }

    @Test
    fun redirects_pointOnlyTheSlotsOfTheMergedAwayTrackerAtTheKeptOne() =
        runBlocking {
            val store = InMemoryTileSlotStore(mapOf(0 to "dup", 1 to "other", 2 to "dup"))
            TileSlotRedirects(store).redirect("dup", "kept")
            assertEquals(mapOf(0 to "kept", 1 to "other", 2 to "kept"), store.mapping().first())
        }
}
