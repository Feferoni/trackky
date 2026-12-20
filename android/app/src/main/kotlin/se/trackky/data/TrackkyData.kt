package se.trackky.data

import kotlinx.coroutines.flow.Flow
import se.trackky.cost.CostSetup

/** What the UI needs from the data layer; [TrackkyRepository] is the real implementation. */
interface TrackkyData {
    /** Active trackers in display order. */
    fun trackers(): Flow<List<Tracker>>

    /** Active trackers in display order followed by the archived ones. */
    fun allTrackers(): Flow<List<Tracker>>

    suspend fun tracker(id: String): Tracker?

    /**
     * Adds an active tracker at the end of the list. Every refusal is reported as [TrackerResult.Invalid].
     * [cost] sets the tracker's fields and cost formula (task 043); null means none.
     */
    suspend fun createTracker(
        name: String,
        icon: String,
        color: Int,
        cost: CostSetup? = null,
    ): TrackerResult

    /** [cost] replaces the fields and the cost formula; null leaves them as they are. */
    suspend fun updateTracker(
        id: String,
        name: String,
        icon: String,
        color: Int,
        cost: CostSetup? = null,
    ): TrackerResult

    suspend fun setArchived(
        id: String,
        archived: Boolean,
    ): TrackerResult

    /**
     * Deletes a tracker and everything logged for it: both disappear from every query at once, and the
     * next sync pushes the tombstone and then wipes the local rows. Null when the id is unknown or
     * already deleted. A deleted tracker never comes back.
     */
    suspend fun deleteTracker(id: String): Tracker?

    /** How many entries [trackerId] has in total (all days); what deleting the tracker would wipe. */
    suspend fun eventCount(trackerId: String): Int

    /** Persists the display order of the active trackers. */
    suspend fun reorderTrackers(orderedIds: List<String>)

    suspend fun logEvent(
        trackerId: String,
        source: EventSource,
    ): Event

    fun todayCount(trackerId: String): Flow<Int>

    fun todayEvents(): Flow<List<Event>>

    suspend fun deleteEvent(eventId: String): Event?

    /** The first [limit] live events matching [query], newest first. Archived trackers' events included. */
    fun history(
        query: EventQuery,
        limit: Int,
    ): Flow<List<Event>>

    /** How many live events [query] matches. */
    fun historyCount(query: EventQuery): Flow<Int>

    /** Ids of every live event [query] matches, newest first. */
    suspend fun historyIds(query: EventQuery): List<String>

    /** Soft-deletes the given events in one transaction; they sync as deletes. Returns how many were live. */
    suspend fun deleteEvents(eventIds: Collection<String>): Int
}
