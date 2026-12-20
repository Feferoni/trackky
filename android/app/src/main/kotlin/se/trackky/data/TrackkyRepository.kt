package se.trackky.data

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import se.trackky.Clock
import se.trackky.cost.CostEvaluator
import se.trackky.cost.CostResult
import se.trackky.cost.CostSetup
import se.trackky.cost.Currencies
import se.trackky.icons.IconCleaner
import se.trackky.icons.IconFiles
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
    private val widgets: WidgetUpdater = WidgetUpdater.None,
    private val iconFiles: IconCleaner = IconCleaner.None,
    /** The currency code stamped on new events (Settings → Display → General); read at each tap. */
    private val currencyCode: () -> String = { Currencies.FALLBACK },
    private val newId: () -> String = { UUID.randomUUID().toString() },
) : TrackkyData {
    override fun trackers(): Flow<List<Tracker>> = trackerDao.observeActive()

    override fun allTrackers(): Flow<List<Tracker>> = trackerDao.observeAll()

    override suspend fun tracker(id: String): Tracker? = trackerDao.get(id)

    override suspend fun createTracker(
        name: String,
        icon: String,
        color: Int,
        cost: CostSetup?,
    ): TrackerResult {
        val invalid = TrackerRules.iconError(icon) ?: TrackerRules.colorError(color) ?: TrackerRules.costError(cost)
        if (invalid != null) return TrackerResult.Invalid(invalid)
        val nowMs = clock.now().toEpochMilli()
        val tracker =
            Tracker(
                id = newId(),
                name = TrackerRules.normalizeName(name),
                icon = icon,
                color = color,
                sortOrder = trackerDao.maxActiveSortOrder() + 1,
                archived = false,
                createdAt = nowMs,
                updatedAt = nowMs,
                fields = cost?.fields.orEmpty(),
                costFormula = cost?.formula,
            )
        val error = trackerDao.insertChecked(tracker)
        if (error != null) return TrackerResult.Invalid(error)
        Timber.i("tracker created id=%s", tracker.id)
        if (cost != null) logCostEdit(tracker.id, cost)
        widgets.refresh()
        return TrackerResult.Saved(tracker)
    }

    override suspend fun updateTracker(
        id: String,
        name: String,
        icon: String,
        color: Int,
        cost: CostSetup?,
    ): TrackerResult {
        val invalid = TrackerRules.iconError(icon) ?: TrackerRules.colorError(color) ?: TrackerRules.costError(cost)
        if (invalid != null) return TrackerResult.Invalid(invalid)
        val current = trackerDao.get(id) ?: return TrackerResult.Invalid(TrackerError.NOT_FOUND)
        val updated =
            current.copy(
                name = TrackerRules.normalizeName(name),
                icon = icon,
                color = color,
                updatedAt = clock.now().toEpochMilli(),
                fields = cost?.fields ?: current.fields,
                costFormula = if (cost != null) cost.formula else current.costFormula,
            )
        val error = trackerDao.updateChecked(updated)
        if (error != null) return TrackerResult.Invalid(error)
        Timber.i("tracker updated id=%s", id)
        if (cost != null && (cost.fields != current.fields || cost.formula != current.costFormula)) {
            logCostEdit(id, cost)
        }
        if (current.icon != icon) deleteIconUnlessShared(current.icon)
        widgets.refresh()
        return TrackerResult.Saved(updated)
    }

    /** Counts only, never values: the log may be shared. */
    private fun logCostEdit(
        id: String,
        cost: CostSetup,
    ) = Timber.i(
        "tracker cost edited id=%s fields=%d operands=%d",
        id,
        cost.fields.size,
        cost.formula?.operandCount() ?: 0,
    )

    override suspend fun setArchived(
        id: String,
        archived: Boolean,
    ): TrackerResult {
        val (tracker, error) = trackerDao.setArchivedChecked(id, archived, clock.now().toEpochMilli())
        if (tracker == null) return TrackerResult.Invalid(checkNotNull(error))
        Timber.i("tracker archived=%s id=%s", archived, id)
        widgets.refresh()
        return TrackerResult.Saved(tracker)
    }

    override suspend fun deleteTracker(id: String): Tracker? {
        val tombstone = trackerDao.deleteChecked(id, clock.now().toEpochMilli())
        if (tombstone == null) {
            Timber.i("tracker delete ignored, no live tracker id=%s", id)
            return null
        }
        Timber.i("tracker deleted id=%s", id)
        deleteIconUnlessShared(tombstone.icon)
        widgets.refresh()
        return tombstone
    }

    /** Icon keys are content hashes now, so two trackers can share one file: keep it while another uses it. */
    private suspend fun deleteIconUnlessShared(key: String) {
        if (key !in trackerDao.liveIcons()) iconFiles.delete(key)
    }

    /**
     * Deletes uploaded-icon files that no live tracker uses any more (an abandoned edit, a tracker deleted
     * on another device, an icon replaced by a sync). Run once at app start. Returns how many files went.
     */
    suspend fun removeOrphanIcons(files: IconFiles): Int {
        val removed = files.removeExcept(trackerDao.liveIcons().toSet())
        if (removed > 0) Timber.i("removed %d orphaned icon files", removed)
        return removed
    }

    override suspend fun eventCount(trackerId: String): Int = eventDao.countForTracker(trackerId)

    override suspend fun reorderTrackers(orderedIds: List<String>) {
        trackerDao.applyOrder(orderedIds, clock.now().toEpochMilli())
        Timber.i("trackers reordered")
        widgets.refresh()
    }

    /**
     * Records one event for [trackerId] at the current instant, with the device's current UTC offset.
     * Fails with [IllegalArgumentException] for an unknown tracker.
     */
    override suspend fun logEvent(
        trackerId: String,
        source: EventSource,
    ): Event {
        val tracker = requireNotNull(trackerDao.get(trackerId)) { "unknown tracker: $trackerId" }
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
            ).withCost(tracker)
        eventDao.insert(event)
        Timber.i(
            "event logged id=%s tracker=%s source=%s cost=%s",
            event.id,
            trackerId,
            source.wireName,
            if (event.costMicros != null) "stamped" else "none",
        )
        widgets.refresh()
        return event
    }

    /**
     * Stamps what this tap cost, from the tracker's formula and values as they are now, in the app's
     * currency now. A tracker without a formula, or one that cannot be computed (a value was cleared on
     * another device), leaves the cost null; the tap is logged either way, and the log says why.
     */
    private fun Event.withCost(tracker: Tracker): Event {
        val formula = tracker.costFormula ?: return this
        return when (val result = CostEvaluator.evaluate(formula, tracker.fields)) {
            is CostResult.Ok -> {
                copy(costMicros = result.micros, currency = currencyCode())
            }

            is CostResult.Failed -> {
                Timber.w("no cost stamped tracker=%s reason=%s", tracker.id, result.reason.wireName)
                this
            }
        }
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
        widgets.refresh()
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
        widgets.refresh()
        return event.copy(deleted = true, synced = false, updatedAt = nowMs)
    }

    override fun history(
        query: EventQuery,
        limit: Int,
    ): Flow<List<Event>> =
        eventDao.observeHistory(query.trackerIds.isEmpty(), query.trackerIds.toList(), query.fromMs, query.toMs, limit)

    override fun historyCount(query: EventQuery): Flow<Int> =
        eventDao.observeHistoryCount(query.trackerIds.isEmpty(), query.trackerIds.toList(), query.fromMs, query.toMs)

    override suspend fun historyIds(query: EventQuery): List<String> =
        eventDao.historyIds(query.trackerIds.isEmpty(), query.trackerIds.toList(), query.fromMs, query.toMs)

    override suspend fun deleteEvents(eventIds: Collection<String>): Int {
        if (eventIds.isEmpty()) return 0
        val changed = eventDao.markDeletedChunked(eventIds, clock.now().toEpochMilli())
        Timber.i("events deleted count=%d", changed)
        if (changed > 0) widgets.refresh()
        return changed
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
