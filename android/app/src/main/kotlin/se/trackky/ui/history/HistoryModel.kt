package se.trackky.ui.history

import se.trackky.cost.Money
import se.trackky.data.Event
import se.trackky.data.EventQuery
import se.trackky.data.EventSource
import se.trackky.data.Tracker
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset

/** The time part of a History filter. */
sealed interface HistoryRange {
    data object All : HistoryRange

    /** From local midnight today. */
    data object Today : HistoryRange

    /** The last 7 local days, today included. */
    data object Days7 : HistoryRange

    /** The last 30 local days, today included. */
    data object Days30 : HistoryRange

    /** Local date-times in the device zone; a null side is open. Both ends are inclusive. */
    data class Custom(
        val from: LocalDateTime? = null,
        val to: LocalDateTime? = null,
    ) : HistoryRange
}

/** The filter of the History screen. Empty [trackerIds] means every tracker. */
data class HistoryFilter(
    val trackerIds: Set<String> = emptySet(),
    val range: HistoryRange = HistoryRange.All,
) {
    val isActive: Boolean get() = trackerIds.isNotEmpty() || range != HistoryRange.All

    /** False when a custom range starts after it ends. */
    val isValid: Boolean
        get() {
            val r = range as? HistoryRange.Custom ?: return true
            return r.from == null || r.to == null || !r.from.isAfter(r.to)
        }

    /** The data-layer query for this filter, resolving relative ranges against [today] in [zone]. */
    fun toQuery(
        today: LocalDate,
        zone: ZoneId,
    ): EventQuery {
        fun startOf(day: LocalDate) = day.atStartOfDay(zone).toInstant().toEpochMilli()
        val (from, to) =
            when (range) {
                HistoryRange.All -> {
                    null to null
                }

                HistoryRange.Today -> {
                    startOf(today) to null
                }

                HistoryRange.Days7 -> {
                    startOf(today.minusDays(DAYS_7 - 1)) to null
                }

                HistoryRange.Days30 -> {
                    startOf(today.minusDays(DAYS_30 - 1)) to null
                }

                is HistoryRange.Custom -> {
                    range.from
                        ?.atZone(zone)
                        ?.toInstant()
                        ?.toEpochMilli() to
                        range.to
                            ?.atZone(zone)
                            ?.toInstant()
                            ?.toEpochMilli()
                }
            }
        return EventQuery(trackerIds, from, to)
    }

    private companion object {
        const val DAYS_7 = 7L
        const val DAYS_30 = 30L
    }
}

data class HistoryRow(
    val id: String,
    val trackerName: String,
    val icon: String,
    /** Local time of day, taken from the event's own stored UTC offset. */
    val time: LocalTime,
    val source: EventSource?,
    /** What this tap cost when it was logged; null when it had no cost. */
    val cost: Money? = null,
)

enum class DayKind { TODAY, YESTERDAY, OTHER }

/** One entry of the History list: a day header or an event row. */
sealed interface HistoryItem {
    data class Header(
        val date: LocalDate,
        val kind: DayKind,
    ) : HistoryItem

    data class Row(
        val row: HistoryRow,
    ) : HistoryItem
}

/**
 * Groups [events] (newest first) under day headers. An event's day is its own local date (UTC timestamp
 * plus the offset stored with it); [today] is the device's current local date and decides the
 * "Today" / "Yesterday" labels. Events whose tracker is unknown are skipped.
 */
fun groupByDay(
    events: List<Event>,
    trackers: Map<String, Tracker>,
    today: LocalDate,
): List<HistoryItem> {
    val items = mutableListOf<HistoryItem>()
    var currentDay: LocalDate? = null
    for (e in events) {
        val tracker = trackers[e.trackerId] ?: continue
        val local =
            Instant
                .ofEpochMilli(e.timestampUtc)
                .atOffset(ZoneOffset.ofTotalSeconds(e.utcOffsetMinutes * SECONDS_PER_MINUTE))
                .toLocalDateTime()
        val day = local.toLocalDate()
        if (day != currentDay) {
            currentDay = day
            val kind =
                when (day) {
                    today -> DayKind.TODAY
                    today.minusDays(1) -> DayKind.YESTERDAY
                    else -> DayKind.OTHER
                }
            items += HistoryItem.Header(day, kind)
        }
        val source = EventSource.entries.firstOrNull { it.wireName == e.source }
        items +=
            HistoryItem.Row(HistoryRow(e.id, tracker.name, tracker.icon, local.toLocalTime(), source, e.stampedCost()))
    }
    return items
}

private fun Event.stampedCost(): Money? = costMicros?.let { micros -> currency?.let { Money(micros, it) } }

private const val SECONDS_PER_MINUTE = 60
