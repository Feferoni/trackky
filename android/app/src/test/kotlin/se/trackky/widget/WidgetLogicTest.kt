package se.trackky.widget

import androidx.datastore.preferences.core.mutablePreferencesOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import se.trackky.FakeClock
import se.trackky.data.EventSource
import se.trackky.icons.TrackerIcons
import se.trackky.ui.main.FakeTrackkyData
import se.trackky.ui.main.testTracker
import java.time.Duration
import java.time.Instant
import java.time.ZoneId

class WidgetLogicTest {
    private val stockholm = ZoneId.of("Europe/Stockholm")
    private val clock = FakeClock(Instant.parse("2026-06-01T10:00:00Z"), stockholm)

    @Test
    fun tap_logsWidgetEvent() =
        runBlocking {
            val data = FakeTrackkyData(clock, listOf(testTracker("a")))
            val handler = WidgetTapHandler(data, clock)
            assertTrue(handler.onTap("a", 7))
            assertEquals(listOf("widget"), data.events.value.map { it.source })
        }

    @Test
    fun tap_unknownTracker_logsNothing() =
        runBlocking {
            val data = FakeTrackkyData(clock, listOf(testTracker("a")))
            assertFalse(WidgetTapHandler(data, clock).onTap("gone", 7))
            assertTrue(data.events.value.isEmpty())
        }

    @Test
    fun tap_repeatWithinDebounce_ignored_laterAccepted_otherTrackerIndependent() =
        runBlocking {
            val data = FakeTrackkyData(clock, listOf(testTracker("a"), testTracker("b", sortOrder = 1)))
            val handler = WidgetTapHandler(data, clock)
            assertTrue(handler.onTap("a", 7))
            clock.set(clock.now().plusMillis(WidgetTapHandler.DEBOUNCE_MS - 1))
            assertFalse(handler.onTap("a", 7))
            assertTrue(handler.onTap("b", 7))
            clock.set(clock.now().plusMillis(WidgetTapHandler.DEBOUNCE_MS))
            assertTrue(handler.onTap("a", 7))
            assertEquals(3, data.events.value.size)
        }

    @Test
    fun tap_archivedTracker_logsNothing() =
        runBlocking {
            val data = FakeTrackkyData(clock, listOf(testTracker("a").copy(archived = true)))
            assertFalse(WidgetTapHandler(data, clock).onTap("a", 7))
            assertTrue(data.events.value.isEmpty())
        }

    private val trackers =
        listOf(
            testTracker("a", "A", 0),
            testTracker("b", "B", 1).copy(icon = "coffee", color = 0xFFFFEB3B.toInt()),
        )

    /** Regression: the widget used to render a snapshot read once, so a tap never showed up. */
    @Test
    fun model_followsTapsWithoutReloading() =
        runBlocking {
            val data = FakeTrackkyData(clock, trackers)
            val handler = WidgetTapHandler(data, clock)
            val flow = widgetModelFlow(data, "b")
            assertEquals(0, (flow.first() as WidgetModel.Tracker).count)
            val seen = mutableListOf<WidgetModel>()
            val job = launch(Dispatchers.Unconfined) { flow.toList(seen) }
            handler.onTap("b", 1)
            clock.set(clock.now().plusMillis(WidgetTapHandler.DEBOUNCE_MS))
            handler.onTap("b", 1)
            assertEquals(listOf(0, 1, 2), seen.map { (it as WidgetModel.Tracker).count })
            val event = data.events.value.last()
            data.deleteEvent(event.id)
            assertEquals(1, (seen.last() as WidgetModel.Tracker).count)
            job.cancel()
        }

    @Test
    fun model_hasIconColorAndLastTime() =
        runBlocking {
            val data = FakeTrackkyData(clock, trackers)
            assertNull((widgetModelFlow(data, "b").first() as WidgetModel.Tracker).lastAt)
            data.logEvent("b", EventSource.TILE)
            val m = widgetModelFlow(data, "b").first() as WidgetModel.Tracker
            assertEquals(TrackerIcons.drawableFor("coffee"), m.iconRes)
            assertEquals(0xFFFFEB3B.toInt(), m.color)
            assertEquals(clock.now(), m.lastAt!!.toInstant())
        }

    @Test
    fun model_unknownIconFallsBack() =
        runBlocking {
            val data = FakeTrackkyData(clock, listOf(testTracker("a").copy(icon = "from_newer_app")))
            assertEquals(
                TrackerIcons.FALLBACK_DRAWABLE,
                (widgetModelFlow(data, "a").first() as WidgetModel.Tracker).iconRes,
            )
        }

    @Test
    fun model_removedWhenArchivedMissingOrUnset() =
        runBlocking {
            val data = FakeTrackkyData(clock, trackers)
            assertTrue(widgetModelFlow(data, "zzz").first() is WidgetModel.Removed)
            assertTrue(widgetModelFlow(data, null).first() is WidgetModel.Removed)
            val flow = widgetModelFlow(data, "a")
            assertTrue(flow.first() is WidgetModel.Tracker)
            data.setArchived("a", true)
            assertTrue(flow.first() is WidgetModel.Removed)
        }

    @Test
    fun trackerKey_roundTrips() {
        val prefs = mutablePreferencesOf()
        assertNull(prefs[WidgetTracker.KEY])
        prefs[WidgetTracker.KEY] = "a"
        assertEquals("a", prefs[WidgetTracker.KEY])
    }

    @Test
    fun contentColor_contrasts() {
        assertEquals(0xFFFFFFFF.toInt(), contentColorFor(0xFF1E88E5.toInt()))
        assertEquals(0xFF000000.toInt(), contentColorFor(0xFFFFEB3B.toInt()))
    }

    @Test
    fun midnightDelay_usesClockZoneAndGrace() {
        // 10:00Z = 12:00 CEST; local midnight is 12h away.
        assertEquals(Duration.ofHours(12).plusSeconds(5), MidnightScheduler.delayUntilNextMidnight(clock))
        clock.setZone(ZoneId.of("Asia/Tokyo")) // 19:00 local -> 5h
        assertEquals(Duration.ofHours(5).plusSeconds(5), MidnightScheduler.delayUntilNextMidnight(clock))
    }

    @Test
    fun midnightDelay_acrossDstChange() {
        // Europe/Stockholm springs forward 2027-03-28 at 02:00; 2027-03-27 23:00 local -> only 1h to midnight, next day 23h long
        clock.set(Instant.parse("2027-03-27T22:00:00Z"))
        assertEquals(Duration.ofHours(1).plusSeconds(5), MidnightScheduler.delayUntilNextMidnight(clock))
        clock.set(Instant.parse("2027-03-27T23:00:00Z")) // 00:00 CET on the 28th
        assertEquals(Duration.ofHours(23).plusSeconds(5), MidnightScheduler.delayUntilNextMidnight(clock))
    }
}
