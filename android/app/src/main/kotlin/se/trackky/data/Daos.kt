package se.trackky.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

/** SQL condition: the event's tracker is not a tombstone. */
private const val LIVE_TRACKER = "trackerId NOT IN (SELECT id FROM tracker WHERE deleted = 1)"

@Dao
abstract class TrackerDao {
    @Insert(onConflict = OnConflictStrategy.ABORT)
    abstract suspend fun insert(tracker: Tracker)

    @Update
    abstract suspend fun update(tracker: Tracker)

    @Query("SELECT * FROM tracker WHERE archived = 0 AND deleted = 0 ORDER BY sortOrder, createdAt, id")
    abstract fun observeActive(): Flow<List<Tracker>>

    /** Active trackers in display order, then archived ones (newest change first). */
    @Query("SELECT * FROM tracker WHERE deleted = 0 ORDER BY archived, sortOrder, createdAt, id")
    abstract fun observeAll(): Flow<List<Tracker>>

    @Query("SELECT * FROM tracker WHERE archived = 0 AND deleted = 0 ORDER BY sortOrder, createdAt, id")
    abstract suspend fun active(): List<Tracker>

    @Query("SELECT * FROM tracker WHERE id = :id AND deleted = 0")
    abstract suspend fun get(id: String): Tracker?

    @Query("SELECT COUNT(*) FROM tracker WHERE deleted = 0")
    abstract suspend fun count(): Int

    /** Icon keys of every tracker that is not deleted (archived ones too); what the icon files must match. */
    @Query("SELECT icon FROM tracker WHERE deleted = 0")
    abstract suspend fun liveIcons(): List<String>

    /** Names of every live tracker (archived ones too, tombstones not) except [excludeId]. */
    @Query("SELECT name FROM tracker WHERE deleted = 0 AND id != :excludeId")
    abstract suspend fun liveNamesExcept(excludeId: String): List<String>

    @Query("SELECT COALESCE(MAX(sortOrder), -1) FROM tracker WHERE archived = 0 AND deleted = 0")
    abstract suspend fun maxActiveSortOrder(): Int

    /**
     * Inserts [tracker] unless its name is invalid or already used by a live tracker. The check and
     * the insert run in one transaction, so two writers cannot both claim a name. Returns the refusal
     * reason, or null when the row was stored.
     */
    @Transaction
    open suspend fun insertChecked(tracker: Tracker): TrackerError? {
        val error = nameCheck(tracker)
        if (error != null) return error
        insert(tracker)
        return null
    }

    /** Like [insertChecked] for an existing row; [TrackerError.NOT_FOUND] when the id is unknown. */
    @Transaction
    open suspend fun updateChecked(tracker: Tracker): TrackerError? {
        if (get(tracker.id) == null) return TrackerError.NOT_FOUND
        val error = nameCheck(tracker)
        if (error != null) return error
        update(tracker)
        return null
    }

    /**
     * Archives or restores a tracker. Restoring puts it last among the active trackers and is refused
     * with [TrackerError.NAME_TAKEN] when a live tracker has the same name meanwhile.
     */
    @Transaction
    open suspend fun setArchivedChecked(
        id: String,
        archived: Boolean,
        now: Long,
    ): Pair<Tracker?, TrackerError?> {
        val current = get(id) ?: return null to TrackerError.NOT_FOUND
        if (current.archived == archived) return current to null
        val changed =
            if (archived) {
                current.copy(archived = true, updatedAt = now)
            } else {
                current.copy(archived = false, sortOrder = maxActiveSortOrder() + 1, updatedAt = now)
            }
        val error = nameCheck(changed)
        if (error != null) return null to error
        update(changed)
        return changed to null
    }

    /**
     * Gives the active trackers the order of [orderedIds] (unknown ids are ignored; active trackers
     * missing from the list keep their relative order after it). Only rows whose position changed are
     * written, with [now] as their new updatedAt.
     */
    @Transaction
    open suspend fun applyOrder(
        orderedIds: List<String>,
        now: Long,
    ) {
        val current = active()
        val byId = current.associateBy { it.id }
        val wanted = orderedIds.distinct().filter { it in byId }
        val ordered = wanted + current.map { it.id }.filter { it !in wanted }
        ordered.forEachIndexed { index, id ->
            val tracker = byId.getValue(id)
            if (tracker.sortOrder != index) update(tracker.copy(sortOrder = index, updatedAt = now))
        }
    }

    @Query("UPDATE tracker SET deleted = 1, updatedAt = :updatedAt WHERE id = :id AND deleted = 0")
    abstract suspend fun markDeleted(
        id: String,
        updatedAt: Long,
    ): Int

    /**
     * Turns a live tracker into a tombstone with a strictly newer `updatedAt` than before (the server
     * only accepts a newer one). Its events disappear from every query at once. Returns the tombstone,
     * or null when the id is unknown or already deleted.
     */
    @Transaction
    open suspend fun deleteChecked(
        id: String,
        now: Long,
    ): Tracker? {
        val current = get(id) ?: return null
        val updatedAt = maxOf(now, current.updatedAt + 1)
        markDeleted(id, updatedAt)
        return current.copy(deleted = true, updatedAt = updatedAt)
    }

    private suspend fun nameCheck(tracker: Tracker): TrackerError? =
        // A name is unique among all live trackers, archived ones included (task 040).
        TrackerRules.nameError(tracker.name, liveNamesExcept(tracker.id))
}

@Dao
abstract class EventDao {
    @Insert(onConflict = OnConflictStrategy.ABORT)
    abstract suspend fun insert(event: Event)

    @Query("SELECT * FROM event WHERE id = :id")
    abstract suspend fun get(id: String): Event?

    /** The most recent live event of a tracker; ties on time are broken by creation time, then id. */
    @Query(
        "SELECT * FROM event WHERE trackerId = :trackerId AND deleted = 0 " +
            "AND " + LIVE_TRACKER + " " +
            "ORDER BY timestampUtc DESC, createdAt DESC, id DESC LIMIT 1",
    )
    abstract suspend fun latestLive(trackerId: String): Event?

    /** Soft delete: the row is kept (and flagged unsynced) so the deletion can sync. */
    @Query("UPDATE event SET deleted = 1, synced = 0, updatedAt = :now WHERE id = :id")
    abstract suspend fun markDeleted(
        id: String,
        now: Long,
    ): Int

    @Query(
        "SELECT * FROM event WHERE synced = 0 AND trackerId NOT IN (SELECT id FROM tracker WHERE deleted = 1) ORDER BY createdAt, id",
    )
    abstract suspend fun unsynced(): List<Event>

    @Query("SELECT COUNT(*) FROM event WHERE deleted = 0 AND " + LIVE_TRACKER)
    abstract suspend fun countLive(): Int

    /** Live events ever logged for one tracker (what deleting that tracker would wipe). */
    @Query("SELECT COUNT(*) FROM event WHERE trackerId = :trackerId AND deleted = 0")
    abstract suspend fun countForTracker(trackerId: String): Int

    @Query("SELECT COUNT(*) FROM event WHERE synced = 0 AND " + LIVE_TRACKER)
    abstract suspend fun countUnsynced(): Int

    @Query("UPDATE event SET synced = 1 WHERE id IN (:ids)")
    abstract suspend fun markSynced(ids: List<String>)

    /**
     * Live events of [trackerId] whose *local* time (UTC timestamp plus the event's own stored
     * offset) lies in [[localFromMs], [localToMs]). The two bounds are local-day boundaries expressed
     * as if the local time were UTC. The extra timestampUtc bounds only let SQLite use the index:
     * real offsets never exceed +-18h, so the window is widened by 18h on each side.
     */
    @Query(
        "SELECT COUNT(*) FROM event WHERE trackerId = :trackerId AND deleted = 0 " +
            "AND " + LIVE_TRACKER + " " +
            "AND timestampUtc >= :localFromMs - 64800000 AND timestampUtc < :localToMs + 64800000 " +
            "AND timestampUtc + utcOffsetMinutes * 60000 >= :localFromMs " +
            "AND timestampUtc + utcOffsetMinutes * 60000 < :localToMs",
    )
    abstract fun observeCountInLocalRange(
        trackerId: String,
        localFromMs: Long,
        localToMs: Long,
    ): Flow<Int>

    /**
     * Live events of every tracker in the same local-day window as [observeCountInLocalRange], newest
     * first (ties broken by creation time, then id).
     */
    @Query(
        "SELECT * FROM event WHERE deleted = 0 AND " + LIVE_TRACKER + " " +
            "AND timestampUtc >= :localFromMs - 64800000 AND timestampUtc < :localToMs + 64800000 " +
            "AND timestampUtc + utcOffsetMinutes * 60000 >= :localFromMs " +
            "AND timestampUtc + utcOffsetMinutes * 60000 < :localToMs " +
            "ORDER BY timestampUtc DESC, createdAt DESC, id DESC",
    )
    abstract fun observeEventsInLocalRange(
        localFromMs: Long,
        localToMs: Long,
    ): Flow<List<Event>>

    /**
     * Live events matching a history filter, newest first (ties broken by creation time, then id).
     * [allTrackers] true ignores [trackerIds]; a null bound is open; both bounds are inclusive.
     */
    @Query(
        "SELECT * FROM event WHERE deleted = 0 AND " + LIVE_TRACKER + " " +
            "AND (:allTrackers = 1 OR trackerId IN (:trackerIds)) " +
            "AND (:fromMs IS NULL OR timestampUtc >= :fromMs) AND (:toMs IS NULL OR timestampUtc <= :toMs) " +
            "ORDER BY timestampUtc DESC, createdAt DESC, id DESC LIMIT :limit",
    )
    abstract fun observeHistory(
        allTrackers: Boolean,
        trackerIds: List<String>,
        fromMs: Long?,
        toMs: Long?,
        limit: Int,
    ): Flow<List<Event>>

    @Query(
        "SELECT COUNT(*) FROM event WHERE deleted = 0 AND " + LIVE_TRACKER + " " +
            "AND (:allTrackers = 1 OR trackerId IN (:trackerIds)) " +
            "AND (:fromMs IS NULL OR timestampUtc >= :fromMs) AND (:toMs IS NULL OR timestampUtc <= :toMs)",
    )
    abstract fun observeHistoryCount(
        allTrackers: Boolean,
        trackerIds: List<String>,
        fromMs: Long?,
        toMs: Long?,
    ): Flow<Int>

    /** Ids of every live event the filter matches (what "select all" selects). */
    @Query(
        "SELECT id FROM event WHERE deleted = 0 AND " + LIVE_TRACKER + " " +
            "AND (:allTrackers = 1 OR trackerId IN (:trackerIds)) " +
            "AND (:fromMs IS NULL OR timestampUtc >= :fromMs) AND (:toMs IS NULL OR timestampUtc <= :toMs) " +
            "ORDER BY timestampUtc DESC, createdAt DESC, id DESC",
    )
    abstract suspend fun historyIds(
        allTrackers: Boolean,
        trackerIds: List<String>,
        fromMs: Long?,
        toMs: Long?,
    ): List<String>

    @Query("UPDATE event SET deleted = 1, synced = 0, updatedAt = :now WHERE id IN (:ids) AND deleted = 0")
    abstract suspend fun markManyDeleted(
        ids: List<String>,
        now: Long,
    ): Int

    /** Soft-deletes many events in one transaction (chunked below SQLite's variable limit). Returns how many changed. */
    @Transaction
    open suspend fun markDeletedChunked(
        ids: Collection<String>,
        now: Long,
    ): Int = ids.distinct().chunked(DELETE_CHUNK).sumOf { markManyDeleted(it, now) }
}

private const val DELETE_CHUNK = 500
