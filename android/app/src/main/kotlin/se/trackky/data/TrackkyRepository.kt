package se.trackky.data

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import se.trackky.Clock
import timber.log.Timber
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.UUID

/**
 * The single place that writes and reads events, shared by the app, the widget and the tile.
 */
class TrackkyRepository(
    private val trackerDao: TrackerDao,
    private val eventDao: EventDao,
    private val clock: Clock,
    private val newId: () -> String = { UUID.randomUUID().toString() },
) : TrackkyData {
    override fun trackers(): Flow<List<Tracker>> = trackerDao.observeActive()

    /**
     * Records one event for [trackerId] at the current instant, with the device's current UTC offset.
     * Fails with [IllegalArgumentException] for an unknown tracker.
     */
    override suspend fun logEvent(
        trackerId: String,
        source: EventSource,
    ): Event {
        requireNotNull(trackerDao.get(trackerId)) { "unknown tracker: $trackerId" }
        val now = clock.now()
        val nowMs = now.toEpochMilli()
        val event =
            Event(
                id = newId(),
                trackerId = trackerId,
                timestampUtc = nowMs,
                utcOffsetMinutes =
                    clock
                        .zone()
                        .rules
                        .getOffset(now)
                        .totalSeconds / SECONDS_PER_MINUTE,
                source = source.wireName,
                deleted = false,
                synced = false,
                createdAt = nowMs,
                updatedAt = nowMs,
            )
        eventDao.insert(event)
        Timber.i("event logged id=%s tracker=%s source=%s", event.id, trackerId, source.wireName)
        return event
    }

    /** Soft-deletes the most recent live event of the tracker. Returns it, or null if there is none. */
    suspend fun undoLast(trackerId: String): Event? {
        val last = eventDao.latestLive(trackerId)
        if (last == null) {
            Timber.i("undo ignored, nothing to undo tracker=%s", trackerId)
            return null
        }
        val nowMs = clock.now().toEpochMilli()
        eventDao.markDeleted(last.id, nowMs)
        Timber.i("event undone id=%s tracker=%s", last.id, trackerId)
        return last.copy(deleted = true, synced = false, updatedAt = nowMs)
    }

    /**
     * Number of live events whose local date (timestamp plus the event's stored offset) is today in
     * the device's current zone. Re-evaluates at local midnight.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    override fun todayCount(trackerId: String): Flow<Int> =
        localDays(clock).flatMapLatest { day ->
            val (fromMs, toMs) = localDayBoundsMs(day)
            eventDao.observeCountInLocalRange(trackerId, fromMs, toMs)
        }

    /** Today's live events of all trackers, newest first. Re-evaluates at local midnight. */
    @OptIn(ExperimentalCoroutinesApi::class)
    override fun todayEvents(): Flow<List<Event>> =
        localDays(clock).flatMapLatest { day ->
            val (fromMs, toMs) = localDayBoundsMs(day)
            eventDao.observeEventsInLocalRange(fromMs, toMs)
        }

    /** Soft-deletes one specific event. Returns it, or null if it is unknown or already deleted. */
    override suspend fun deleteEvent(eventId: String): Event? {
        val event = eventDao.get(eventId)
        if (event == null || event.deleted) {
            Timber.i("delete ignored, no live event id=%s", eventId)
            return null
        }
        val nowMs = clock.now().toEpochMilli()
        eventDao.markDeleted(eventId, nowMs)
        Timber.i("event deleted id=%s tracker=%s", eventId, event.trackerId)
        return event.copy(deleted = true, synced = false, updatedAt = nowMs)
    }

    /** Local-day bounds as if local time were UTC, the form the DAO's range queries expect. */
    private fun localDayBoundsMs(day: LocalDate): Pair<Long, Long> =
        day.atStartOfDay().toInstant(ZoneOffset.UTC).toEpochMilli() to
            day
                .plusDays(1)
                .atStartOfDay()
                .toInstant(ZoneOffset.UTC)
                .toEpochMilli()

    private companion object {
        const val SECONDS_PER_MINUTE = 60
    }
}

private const val MIN_TICK_MS = 1_000L

/** Emits today's local date now and again each time the local day rolls over in the clock's zone. */
internal fun localDays(clock: Clock): Flow<LocalDate> =
    flow {
        while (true) {
            val zone = clock.zone()
            val now = clock.now()
            val day = now.atZone(zone).toLocalDate()
            emit(day)
            val nextMidnight = day.plusDays(1).atStartOfDay(zone).toInstant()
            delay((nextMidnight.toEpochMilli() - now.toEpochMilli()).coerceAtLeast(MIN_TICK_MS))
        }
    }
