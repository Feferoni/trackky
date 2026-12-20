package se.trackky.data

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert

/** A tracker wiped locally because of a tombstone, with the number of its events removed with it. */
data class WipedTracker(
    val id: String,
    val events: Int,
)

/** What a merge of pulled rows changed. */
data class MergeResult(
    /** Includes the trackers in [wiped]. */
    val trackersChanged: Int = 0,
    val eventsChanged: Int = 0,
    /** Pulled events dropped because their tracker is unknown locally. */
    val eventsSkipped: Int = 0,
    val wiped: List<WipedTracker> = emptyList(),
) {
    val changed: Boolean get() = trackersChanged + eventsChanged > 0
}

@Dao
abstract class SyncDao {
    @Query("SELECT * FROM tracker ORDER BY createdAt, id")
    abstract suspend fun allTrackers(): List<Tracker>

    /** Events of a tombstoned tracker are not pushed: the server tombstones them with the tracker. */
    @Query(
        "SELECT * FROM event WHERE synced = 0 " +
            "AND trackerId NOT IN (SELECT id FROM tracker WHERE deleted = 1) ORDER BY createdAt, id",
    )
    abstract suspend fun unsyncedEvents(): List<Event>

    @Query("SELECT * FROM tracker WHERE id = :id")
    abstract suspend fun tracker(id: String): Tracker?

    @Query("SELECT * FROM event WHERE id = :id")
    abstract suspend fun event(id: String): Event?

    @Query("DELETE FROM event WHERE trackerId = :trackerId")
    abstract suspend fun deleteEventsOf(trackerId: String): Int

    @Query("DELETE FROM tracker WHERE id = :id")
    abstract suspend fun deleteTrackerRow(id: String)

    /** Removes the tracker row and all its events. Returns how many events went. */
    @Transaction
    open suspend fun wipeTracker(id: String): Int {
        val events = deleteEventsOf(id)
        deleteTrackerRow(id)
        return events
    }

    /**
     * Drops local tombstones the server has acknowledged (their ids were in `accepted_tracker_ids`),
     * together with the tracker's events. Only rows that are still tombstones are touched. Returns what
     * was wiped.
     */
    @Transaction
    open suspend fun purgeTombstones(ids: Collection<String>): List<WipedTracker> =
        ids.mapNotNull { id ->
            if (tracker(id)?.deleted == true) WipedTracker(id, wipeTracker(id)) else null
        }

    @Query("SELECT * FROM tracker WHERE deleted = 0 ORDER BY createdAt, id")
    abstract suspend fun liveTrackers(): List<Tracker>

    @Query("SELECT COUNT(*) FROM event WHERE trackerId = :trackerId")
    abstract suspend fun eventCountAll(trackerId: String): Int

    /**
     * Moves every event of [from] (soft-deleted ones too) to [to] and flags it unsynced. The new `updatedAt` is
     * at least [minUpdatedAt] and always newer than before: the server tombstones the events of a deleted tracker
     * with the tracker's `updatedAt`, so a move must be newer than that tombstone to win.
     */
    @Query(
        "UPDATE event SET trackerId = :to, synced = 0, " +
            "updatedAt = MAX(:minUpdatedAt, updatedAt + 1) WHERE trackerId = :from",
    )
    abstract suspend fun moveEvents(
        from: String,
        to: String,
        minUpdatedAt: Long,
    ): Int

    /**
     * Groups of same-named live trackers as (removed, kept) pairs: in a group the earliest `createdAt`, then the
     * lowest `id`, is kept. Pure function of the stored rows, so every device picks the same one.
     */
    @Transaction
    open suspend fun duplicatePlan(): List<Pair<String, String>> =
        liveTrackers()
            .groupBy { TrackerRules.nameKey(it.name) }
            .values
            .filter { it.size > 1 }
            .flatMap { group ->
                val sorted = group.sortedWith(compareBy({ it.createdAt }, { it.id }))
                sorted.drop(1).map { it.id to sorted.first().id }
            }

    /**
     * Folds each group of same-named live trackers into its kept tracker, in one transaction: the events move
     * (`trackerId`, newer `updatedAt`, unsynced) and the duplicate becomes a normal tombstone with a newer
     * `updatedAt` (so the deletion syncs). The kept tracker is not touched. Does nothing when no names clash.
     */
    @Transaction
    open suspend fun mergeDuplicateNames(now: Long): List<MergedTracker> {
        val live = liveTrackers().groupBy { TrackerRules.nameKey(it.name) }.values.filter { it.size > 1 }
        val merged = mutableListOf<MergedTracker>()
        for (group in live.sortedBy { g -> g.minOf { it.createdAt } }) {
            val sorted = group.sortedWith(compareBy({ it.createdAt }, { it.id }))
            val kept = sorted.first()
            for (dup in sorted.drop(1)) {
                val tombstoneAt = maxOf(now, dup.updatedAt + 1)
                val count = eventCountAll(dup.id)
                moveEvents(dup.id, kept.id, tombstoneAt + 1)
                upsertTracker(dup.copy(deleted = true, updatedAt = tombstoneAt))
                merged += MergedTracker(dup.id, kept.id, count)
            }
        }
        return merged
    }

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
        // A tracker tombstone is final: wipe the tracker and its events whatever their updatedAt, and
        // ignore every other pulled row for that id (also later in this batch).
        val wiped = mutableListOf<WipedTracker>()
        val tombstoned = trackers.filter { it.deleted }.map { it.id }.toSet()
        for (id in tombstoned) {
            if (tracker(id) != null) {
                wiped += WipedTracker(id, wipeTracker(id))
                trackersChanged++
            }
        }
        for (incoming in trackers) {
            if (incoming.id in tombstoned) continue
            val current = tracker(incoming.id)
            if (current == null) {
                upsertTracker(incoming)
                trackersChanged++
            } else if (current.deleted) {
                // Our own, not yet acknowledged tombstone beats a live row. The server only takes a
                // tombstone with a newer updatedAt than the stored row, so move ours past it.
                if (incoming.updatedAt >= current.updatedAt) {
                    upsertTracker(current.copy(updatedAt = incoming.updatedAt + 1))
                }
            } else if (incoming.updatedAt > current.updatedAt) {
                upsertTracker(incoming.copy(createdAt = current.createdAt))
                trackersChanged++
            }
        }
        var eventsChanged = 0
        var skipped = 0
        for (incoming in events) {
            if (incoming.trackerId in tombstoned || tracker(incoming.trackerId)?.deleted == true) continue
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
        return MergeResult(trackersChanged, eventsChanged, skipped, wiped)
    }
}
