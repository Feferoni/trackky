package se.trackky.data

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert

/** What a merge of pulled rows changed. */
data class MergeResult(
    val trackersChanged: Int = 0,
    val eventsChanged: Int = 0,
    /** Pulled events dropped because their tracker is unknown locally. */
    val eventsSkipped: Int = 0,
) {
    val changed: Boolean get() = trackersChanged + eventsChanged > 0
}

@Dao
abstract class SyncDao {
    @Query("SELECT * FROM tracker ORDER BY createdAt, id")
    abstract suspend fun allTrackers(): List<Tracker>

    @Query("SELECT * FROM event WHERE synced = 0 ORDER BY createdAt, id")
    abstract suspend fun unsyncedEvents(): List<Event>

    @Query("SELECT * FROM tracker WHERE id = :id")
    abstract suspend fun tracker(id: String): Tracker?

    @Query("SELECT * FROM event WHERE id = :id")
    abstract suspend fun event(id: String): Event?

    @Upsert
    abstract suspend fun upsertTracker(tracker: Tracker)

    @Upsert
    abstract suspend fun upsertEvent(event: Event)

    /** Marks the event synced only if it still has the `updatedAt` that was sent (it may have been edited since). */
    @Query("UPDATE event SET synced = 1 WHERE id = :id AND updatedAt = :updatedAt")
    abstract suspend fun markSyncedIfUnchanged(
        id: String,
        updatedAt: Long,
    )

    @Transaction
    open suspend fun markPushed(events: List<Event>) {
        events.forEach { markSyncedIfUnchanged(it.id, it.updatedAt) }
    }

    /**
     * Applies pulled rows with the server's rule: an incoming row replaces the stored one only if its
     * `updatedAt` is strictly newer (a tie keeps the local row). `createdAt` never changes after the first
     * insert. Pulled events are stored as synced. Trackers go first so events find their tracker.
     */
    @Transaction
    open suspend fun merge(
        trackers: List<Tracker>,
        events: List<Event>,
    ): MergeResult {
        var trackersChanged = 0
        for (incoming in trackers) {
            val current = tracker(incoming.id)
            if (current == null) {
                upsertTracker(incoming)
                trackersChanged++
            } else if (incoming.updatedAt > current.updatedAt) {
                upsertTracker(incoming.copy(createdAt = current.createdAt))
                trackersChanged++
            }
        }
        var eventsChanged = 0
        var skipped = 0
        for (incoming in events) {
            if (tracker(incoming.trackerId) == null) {
                skipped++
                continue
            }
            val current = event(incoming.id)
            if (current == null) {
                upsertEvent(incoming.copy(synced = true))
                eventsChanged++
            } else if (incoming.updatedAt > current.updatedAt) {
                upsertEvent(incoming.copy(synced = true, createdAt = current.createdAt))
                eventsChanged++
            }
        }
        return MergeResult(trackersChanged, eventsChanged, skipped)
    }
}
