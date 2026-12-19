package se.trackky.ui.main

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.TestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import se.trackky.FakeClock
import se.trackky.data.Event
import se.trackky.data.EventSource
import se.trackky.data.Tracker
import se.trackky.data.TrackkyData
import se.trackky.data.localDays
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

/**
 * In-memory [TrackkyData]. Local-day handling reuses the real [localDays] driven by the fake clock,
 * so rollover happens in virtual time when the test scheduler advances.
 */
class FakeTrackkyData(
    private val clock: FakeClock,
    initialTrackers: List<Tracker>,
) : TrackkyData {
    val trackerList = MutableStateFlow(initialTrackers)
    val events = MutableStateFlow<List<Event>>(emptyList())
    private var counter = 0

    override fun trackers(): Flow<List<Tracker>> = trackerList

    override suspend fun logEvent(
        trackerId: String,
        source: EventSource,
    ): Event {
        require(trackerList.value.any { it.id == trackerId }) { "unknown tracker: $trackerId" }
        val now = clock.now()
        val event =
            Event(
                id = "e${counter++}",
                trackerId = trackerId,
                timestampUtc = now.toEpochMilli(),
                utcOffsetMinutes =
                    clock
                        .zone()
                        .rules
                        .getOffset(now)
                        .totalSeconds / 60,
                source = source.wireName,
                deleted = false,
                synced = false,
                createdAt = now.toEpochMilli(),
                updatedAt = now.toEpochMilli(),
            )
        events.value = events.value + event
        return event
    }

    override fun todayCount(trackerId: String): Flow<Int> =
        todayEvents().map { list -> list.count { it.trackerId == trackerId } }

    override fun todayEvents(): Flow<List<Event>> =
        combine(localDays(clock), events) { day, all ->
            all.filter { !it.deleted && it.localDate() == day }.reversed().sortedByDescending { it.timestampUtc }
        }

    override suspend fun deleteEvent(eventId: String): Event? {
        val e = events.value.firstOrNull { it.id == eventId && !it.deleted } ?: return null
        val gone = e.copy(deleted = true)
        events.value = events.value.map { if (it.id == eventId) gone else it }
        return gone
    }

    private fun Event.localDate(): LocalDate =
        Instant
            .ofEpochMilli(timestampUtc)
            .atOffset(ZoneOffset.ofTotalSeconds(utcOffsetMinutes * 60))
            .toLocalDate()
}

fun testTracker(
    id: String,
    name: String = "T-$id",
    sortOrder: Int = 0,
) = Tracker(
    id = id,
    name = name,
    icon = "leaf",
    color = 0xFF1E88E5.toInt(),
    sortOrder = sortOrder,
    archived = false,
    createdAt = 1,
    updatedAt = 1,
)

/** Replaces Dispatchers.Main with an eager test dispatcher so viewModelScope runs in virtual time. */
@OptIn(ExperimentalCoroutinesApi::class)
class MainDispatcherRule(
    val dispatcher: TestDispatcher = UnconfinedTestDispatcher(),
) : TestWatcher() {
    override fun starting(description: Description) = Dispatchers.setMain(dispatcher)

    override fun finished(description: Description) = Dispatchers.resetMain()
}
