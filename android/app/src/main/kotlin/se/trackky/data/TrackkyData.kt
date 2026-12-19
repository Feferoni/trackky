package se.trackky.data

import kotlinx.coroutines.flow.Flow

/** What the UI needs from the data layer; [TrackkyRepository] is the real implementation. */
interface TrackkyData {
    /** Active trackers in display order. */
    fun trackers(): Flow<List<Tracker>>

    /** Active trackers in display order followed by the archived ones. */
    fun allTrackers(): Flow<List<Tracker>>

    suspend fun tracker(id: String): Tracker?

    /** Adds an active tracker at the end of the list. Every refusal is reported as [TrackerResult.Invalid]. */
    suspend fun createTracker(
        name: String,
        icon: String,
        color: Int,
    ): TrackerResult

    suspend fun updateTracker(
        id: String,
        name: String,
        icon: String,
        color: Int,
    ): TrackerResult

    suspend fun setArchived(
        id: String,
        archived: Boolean,
    ): TrackerResult

    /** Persists the display order of the active trackers. */
    suspend fun reorderTrackers(orderedIds: List<String>)

    suspend fun logEvent(
        trackerId: String,
        source: EventSource,
    ): Event

    fun todayCount(trackerId: String): Flow<Int>

    fun todayEvents(): Flow<List<Event>>

    suspend fun deleteEvent(eventId: String): Event?
}
