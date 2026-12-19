package se.trackky.data

import kotlinx.coroutines.flow.Flow

/** What the UI needs from the data layer; [TrackkyRepository] is the real implementation. */
interface TrackkyData {
    fun trackers(): Flow<List<Tracker>>

    suspend fun logEvent(
        trackerId: String,
        source: EventSource,
    ): Event

    fun todayCount(trackerId: String): Flow<Int>

    fun todayEvents(): Flow<List<Event>>

    suspend fun deleteEvent(eventId: String): Event?
}
