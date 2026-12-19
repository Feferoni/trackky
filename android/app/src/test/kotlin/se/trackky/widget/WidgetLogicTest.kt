package se.trackky.widget

import androidx.datastore.preferences.core.mutablePreferencesOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import se.trackky.FakeClock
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
            assertTrue(handler.onTap("a"))
            assertEquals(listOf("widget"), data.events.value.map { it.source })
        }

    @Test
    fun tap_unknownTracker_logsNothing() =
        runBlocking {
            val data = FakeTrackkyData(clock, listOf(testTracker("a")))
            assertFalse(WidgetTapHandler(data, clock).onTap("gone"))
            assertTrue(data.events.value.isEmpty())
        }

    @Test
    fun tap_repeatWithinDebounce_ignored_laterAccepted_otherTrackerIndependent() =
        runBlocking {
            val data = FakeTrackkyData(clock, listOf(testTracker("a"), testTracker("b", sortOrder = 1)))
            val handler = WidgetTapHandler(data, clock)
            assertTrue(handler.onTap("a"))
            clock.set(clock.now().plusMillis(WidgetTapHandler.DEBOUNCE_MS - 1))
            assertFalse(handler.onTap("a"))
            assertTrue(handler.onTap("b"))
            clock.set(clock.now().plusMillis(WidgetTapHandler.DEBOUNCE_MS))
            assertTrue(handler.onTap("a"))
            assertEquals(3, data.events.value.size)
        }

    private val trackers =
        listOf(
            testTracker("a", "A", 0),
            testTracker("b", "B", 1).copy(icon = "coffee", color = 0xFFFFEB3B.toInt()),
            testTracker("c", "C", 2).copy(archived = true),
        )

    @Test
    fun items_defaultAllActive_withCountsAndIcons() {
        val items = buildWidgetItems(trackers, null, mapOf("a" to 3))
        assertEquals(listOf("a", "b"), items.map { it.id })
        assertEquals(listOf(3, 0), items.map { it.count })
        assertEquals(TrackerIcons.drawableFor("coffee"), items[1].iconRes)
    }

    @Test
    fun items_selectionFilters_dropsArchivedAndUnknown_keepsTrackerOrder() {
        val items = buildWidgetItems(trackers, setOf("b", "c", "zzz", "a"), emptyMap())
        assertEquals(listOf("a", "b"), items.map { it.id })
        assertTrue(buildWidgetItems(trackers, emptySet(), emptyMap()).isEmpty())
    }

    @Test
    fun items_unknownIconFallsBack() {
        val items = buildWidgetItems(listOf(testTracker("a").copy(icon = "from_newer_app")), null, emptyMap())
        assertEquals(TrackerIcons.FALLBACK_DRAWABLE, items.single().iconRes)
    }

    @Test
    fun selection_toStore_allMeansAbsent() {
        assertNull(WidgetSelection.toStore(setOf("a", "b"), listOf("a", "b")))
        assertEquals(setOf("a"), WidgetSelection.toStore(setOf("a", "gone"), listOf("a", "b")))
        assertEquals(emptySet<String>(), WidgetSelection.toStore(emptySet(), listOf("a", "b")))
    }

    @Test
    fun selection_read() {
        val prefs = mutablePreferencesOf()
        assertNull(WidgetSelection.read(prefs))
        prefs[WidgetSelection.KEY] = setOf("a")
        assertEquals(setOf("a"), WidgetSelection.read(prefs))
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
