package se.trackky.ui.history

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import se.trackky.data.Event
import se.trackky.data.EventSource
import se.trackky.ui.main.testTracker
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId

class HistoryModelTest {
    private val trackers = mapOf("a" to testTracker("a", "Snus"), "b" to testTracker("b", "Leaf"))

    private fun ev(
        id: String,
        utc: String,
        offsetMinutes: Int,
        source: EventSource = EventSource.APP,
        tracker: String = "a",
    ) = Event(id, tracker, Instant.parse(utc).toEpochMilli(), offsetMinutes, source.wireName, false, false, 1, 1)

    @Test
    fun grouping_usesEachEventsOwnOffset_acrossMidnight() {
        // 22:30Z is 00:30 the next day on +2, but 23:30 the same day on +1.
        val events =
            listOf(
                ev("e3", "2026-06-02T22:30:00Z", 120),
                ev("e2", "2026-06-01T22:30:00Z", 120),
                ev("e1", "2026-06-01T22:30:00Z", 60),
            )
        val items = groupByDay(events, trackers, LocalDate.of(2026, 6, 3))
        assertEquals(
            listOf(
                HistoryItem.Header(LocalDate.of(2026, 6, 3), DayKind.TODAY),
                "e3",
                HistoryItem.Header(LocalDate.of(2026, 6, 2), DayKind.YESTERDAY),
                "e2",
                HistoryItem.Header(LocalDate.of(2026, 6, 1), DayKind.OTHER),
                "e1",
            ),
            items.map { if (it is HistoryItem.Row) it.row.id else it },
        )
        assertEquals(LocalTime.of(0, 30), (items[1] as HistoryItem.Row).row.time)
        assertEquals(LocalTime.of(23, 30), (items[5] as HistoryItem.Row).row.time)
    }

    @Test
    fun grouping_onlyOneHeaderPerDay_andCarriesTrackerAndSource() {
        val items =
            groupByDay(
                listOf(
                    ev("e2", "2026-06-01T10:00:00Z", 0, EventSource.WIDGET, "b"),
                    ev("e1", "2026-06-01T09:00:00Z", 0, EventSource.TILE),
                ),
                trackers,
                LocalDate.of(2026, 6, 1),
            )
        assertEquals(3, items.size)
        val row = (items[1] as HistoryItem.Row).row
        assertEquals("Leaf", row.trackerName)
        assertEquals(EventSource.WIDGET, row.source)
        assertEquals(EventSource.TILE, (items[2] as HistoryItem.Row).row.source)
    }

    @Test
    fun grouping_skipsUnknownTrackers_andUnknownSourcesHaveNoLabel() {
        val unknown = ev("x", "2026-06-01T10:00:00Z", 0, tracker = "zzz")
        val odd = ev("y", "2026-06-01T10:00:00Z", 0).copy(source = "robot")
        val items = groupByDay(listOf(unknown, odd), trackers, LocalDate.of(2026, 6, 1))
        assertEquals(2, items.size)
        assertNull((items[1] as HistoryItem.Row).row.source)
        assertTrue(groupByDay(emptyList(), trackers, LocalDate.of(2026, 6, 1)).isEmpty())
    }

    @Test
    fun today_isRelativeToTheDeviceDay_notTheEventZone() {
        val items = groupByDay(listOf(ev("e", "2026-06-01T12:00:00Z", -480)), trackers, LocalDate.of(2026, 6, 2))
        assertEquals(DayKind.YESTERDAY, (items[0] as HistoryItem.Header).kind)
    }

    private val stockholm = ZoneId.of("Europe/Stockholm")
    private val today = LocalDate.of(2026, 6, 10)

    private fun ms(
        text: String,
        zone: ZoneId,
    ) = LocalDateTime
        .parse(text)
        .atZone(zone)
        .toInstant()
        .toEpochMilli()

    @Test
    fun presets_startAtLocalMidnight_inTheDeviceZone() {
        fun from(range: HistoryRange) = HistoryFilter(range = range).toQuery(today, stockholm).fromMs
        assertNull(from(HistoryRange.All))
        assertEquals(ms("2026-06-10T00:00", stockholm), from(HistoryRange.Today))
        assertEquals(ms("2026-06-04T00:00", stockholm), from(HistoryRange.Days7))
        assertEquals(ms("2026-05-12T00:00", stockholm), from(HistoryRange.Days30))
        val tokyo = ZoneId.of("Asia/Tokyo")
        assertEquals(
            ms("2026-06-10T00:00", tokyo),
            HistoryFilter(range = HistoryRange.Today).toQuery(today, tokyo).fromMs,
        )
        assertNull(HistoryFilter(range = HistoryRange.Days7).toQuery(today, stockholm).toMs)
    }

    @Test
    fun presets_followTheDstChange() {
        // 2026-03-29 is the spring-forward day in Stockholm: that local day is 23h long.
        val q = HistoryFilter(range = HistoryRange.Days7).toQuery(LocalDate.of(2026, 4, 1), stockholm)
        assertEquals(ms("2026-03-26T00:00", stockholm), q.fromMs)
    }

    @Test
    fun custom_resolvesBothEndsInTheZone_andKeepsTrackerIds() {
        val f =
            HistoryFilter(
                setOf("a"),
                HistoryRange.Custom(LocalDateTime.parse("2026-06-01T08:15"), LocalDateTime.parse("2026-06-02T17:45")),
            )
        val q = f.toQuery(today, stockholm)
        assertEquals(setOf("a"), q.trackerIds)
        assertEquals(ms("2026-06-01T08:15", stockholm), q.fromMs)
        assertEquals(ms("2026-06-02T17:45", stockholm), q.toMs)
        val open = HistoryFilter(range = HistoryRange.Custom(to = LocalDateTime.parse("2026-06-02T17:45")))
        assertNull(open.toQuery(today, stockholm).fromMs)
    }

    @Test
    fun validity_fromMustNotBeAfterTo() {
        val a = LocalDateTime.parse("2026-06-01T08:00")
        val b = LocalDateTime.parse("2026-06-01T09:00")
        assertTrue(HistoryFilter(range = HistoryRange.Custom(a, b)).isValid)
        assertTrue(HistoryFilter(range = HistoryRange.Custom(a, a)).isValid)
        assertFalse(HistoryFilter(range = HistoryRange.Custom(b, a)).isValid)
        assertTrue(HistoryFilter(range = HistoryRange.Custom(b, null)).isValid)
        assertTrue(HistoryFilter(range = HistoryRange.Today).isValid)
    }

    @Test
    fun isActive_onlyWhenSomethingIsFiltered() {
        assertFalse(HistoryFilter().isActive)
        assertTrue(HistoryFilter(setOf("a")).isActive)
        assertTrue(HistoryFilter(range = HistoryRange.Days7).isActive)
    }
}
