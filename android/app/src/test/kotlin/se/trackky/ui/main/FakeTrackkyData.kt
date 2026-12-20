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
import se.trackky.cost.CostSetup
import se.trackky.data.Event
import se.trackky.data.EventQuery
import se.trackky.data.EventSource
import se.trackky.data.Tracker
import se.trackky.data.TrackerError
import se.trackky.data.TrackerResult
import se.trackky.data.TrackerRules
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

    /** Ids passed to [deleteTracker], in call order. */
    val deleteCalls = mutableListOf<String>()

    override fun trackers(): Flow<List<Tracker>> =
        trackerList.map { all ->
            all
                .filter {
                    !it.archived
                }.sortedBy { it.sortOrder }
        }

    override fun allTrackers(): Flow<List<Tracker>> =
        trackerList.map { all -> all.sortedWith(compareBy({ it.archived }, { it.sortOrder })) }

    override suspend fun tracker(id: String): Tracker? = trackerList.value.firstOrNull { it.id == id }

    private fun invalid(error: TrackerError) = TrackerResult.Invalid(error)

    private fun check(
        id: String?,
        name: String,
        icon: String,
        color: Int,
    ): TrackerError? {
        // Names are unique among all live trackers, archived ones included.
        val others = trackerList.value.filter { it.id != id }.map { it.name }
        return TrackerRules.nameError(name, others) ?: TrackerRules.iconError(icon) ?: TrackerRules.colorError(color)
    }

    override suspend fun createTracker(
        name: String,
        icon: String,
        color: Int,
        cost: CostSetup?,
    ): TrackerResult {
        check(null, name, icon, color)?.let { return invalid(it) }
        TrackerRules.costError(cost)?.let { return invalid(it) }
        val t =
            Tracker(
                "n${counter++}",
                TrackerRules.normalizeName(name),
                icon,
                color,
                (trackerList.value.filter { !it.archived }.maxOfOrNull { it.sortOrder } ?: -1) + 1,
                false,
                clock.now().toEpochMilli(),
                clock.now().toEpochMilli(),
                fields = cost?.fields.orEmpty(),
                costFormula = cost?.formula,
            )
        trackerList.value = trackerList.value + t
        return TrackerResult.Saved(t)
    }

    override suspend fun updateTracker(
        id: String,
        name: String,
        icon: String,
        color: Int,
        cost: CostSetup?,
    ): TrackerResult {
        val current = tracker(id) ?: return invalid(TrackerError.NOT_FOUND)
        check(id, name, icon, color)?.let { return invalid(it) }
        TrackerRules.costError(cost)?.let { return invalid(it) }
        val t =
            current.copy(
                name = TrackerRules.normalizeName(name),
                icon = icon,
                color = color,
                updatedAt = clock.now().toEpochMilli(),
                fields = cost?.fields ?: current.fields,
                costFormula = if (cost != null) cost.formula else current.costFormula,
            )
        trackerList.value = trackerList.value.map { if (it.id == id) t else it }
        return TrackerResult.Saved(t)
    }

    override suspend fun setArchived(
        id: String,
        archived: Boolean,
    ): TrackerResult {
        val current = tracker(id) ?: return invalid(TrackerError.NOT_FOUND)
        val sortOrder = (trackerList.value.filter { !it.archived }.maxOfOrNull { it.sortOrder } ?: -1) + 1
        val t =
            current.copy(
                archived = archived,
                sortOrder = if (archived) current.sortOrder else sortOrder,
                updatedAt = clock.now().toEpochMilli(),
            )
        if (!archived) check(id, t.name, t.icon, t.color)?.let { return invalid(it) }
        trackerList.value = trackerList.value.map { if (it.id == id) t else it }
        return TrackerResult.Saved(t)
    }

    override suspend fun deleteTracker(id: String): Tracker? {
        deleteCalls += id
        val current = tracker(id) ?: return null
        trackerList.value = trackerList.value.filter { it.id != id }
        return current.copy(deleted = true)
    }

    override suspend fun eventCount(trackerId: String): Int =
        events.value.count { it.trackerId == trackerId && !it.deleted }

    override suspend fun reorderTrackers(orderedIds: List<String>) {
        trackerList.value =
            trackerList.value.map { t ->
                val index = orderedIds.indexOf(t.id)
                if (index >= 0 && !t.archived) t.copy(sortOrder = index) else t
            }
    }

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

    private fun matches(
        e: Event,
        q: EventQuery,
    ) = !e.deleted &&
        trackerList.value.any { it.id == e.trackerId } &&
        (q.trackerIds.isEmpty() || e.trackerId in q.trackerIds) &&
        (q.fromMs == null || e.timestampUtc >= q.fromMs) &&
        (q.toMs == null || e.timestampUtc <= q.toMs)

    override fun history(
        query: EventQuery,
        limit: Int,
    ): Flow<List<Event>> =
        events.map { all ->
            all
                .filter {
                    matches(it, query)
                }.sortedWith(compareByDescending<Event> { it.timestampUtc }.thenByDescending { it.id })
                .take(limit)
        }

    override fun historyCount(query: EventQuery): Flow<Int> = events.map { all -> all.count { matches(it, query) } }

    override suspend fun historyIds(query: EventQuery): List<String> =
        events.value
            .filter { matches(it, query) }
            .sortedByDescending { it.timestampUtc }
            .map { it.id }

    /** Id lists passed to [deleteEvents], in call order. */
    val bulkDeletes = mutableListOf<List<String>>()

    override suspend fun deleteEvents(eventIds: Collection<String>): Int {
        bulkDeletes += eventIds.toList()
        val ids = eventIds.toSet()
        val live = events.value.count { it.id in ids && !it.deleted }
        events.value = events.value.map { if (it.id in ids) it.copy(deleted = true) else it }
        return live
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
    icon = "eco",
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
