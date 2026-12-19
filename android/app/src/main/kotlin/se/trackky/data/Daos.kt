package se.trackky.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface TrackerDao {
    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(tracker: Tracker)

    @Update
    suspend fun update(tracker: Tracker)

    @Query("SELECT * FROM tracker WHERE archived = 0 ORDER BY sortOrder, createdAt, id")
    fun observeActive(): Flow<List<Tracker>>

    @Query("SELECT * FROM tracker WHERE id = :id")
    suspend fun get(id: String): Tracker?

    @Query("SELECT COUNT(*) FROM tracker")
    suspend fun count(): Int
}

@Dao
interface EventDao {
    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(event: Event)

    @Query("SELECT * FROM event WHERE id = :id")
    suspend fun get(id: String): Event?

    /** The most recent live event of a tracker; ties on time are broken by creation time, then id. */
    @Query(
        "SELECT * FROM event WHERE trackerId = :trackerId AND deleted = 0 " +
            "ORDER BY timestampUtc DESC, createdAt DESC, id DESC LIMIT 1",
    )
    suspend fun latestLive(trackerId: String): Event?

    /** Soft delete: the row is kept (and flagged unsynced) so the deletion can sync. */
    @Query("UPDATE event SET deleted = 1, synced = 0, updatedAt = :now WHERE id = :id")
    suspend fun markDeleted(
        id: String,
        now: Long,
    ): Int

    @Query("SELECT * FROM event WHERE synced = 0 ORDER BY createdAt, id")
    suspend fun unsynced(): List<Event>

    @Query("UPDATE event SET synced = 1 WHERE id IN (:ids)")
    suspend fun markSynced(ids: List<String>)

    /**
     * Live events of [trackerId] whose *local* time (UTC timestamp plus the event's own stored
     * offset) lies in [[localFromMs], [localToMs]). The two bounds are local-day boundaries expressed
     * as if the local time were UTC. The extra timestampUtc bounds only let SQLite use the index:
     * real offsets never exceed +-18h, so the window is widened by 18h on each side.
     */
    @Query(
        "SELECT COUNT(*) FROM event WHERE trackerId = :trackerId AND deleted = 0 " +
            "AND timestampUtc >= :localFromMs - 64800000 AND timestampUtc < :localToMs + 64800000 " +
            "AND timestampUtc + utcOffsetMinutes * 60000 >= :localFromMs " +
            "AND timestampUtc + utcOffsetMinutes * 60000 < :localToMs",
    )
    fun observeCountInLocalRange(
        trackerId: String,
        localFromMs: Long,
        localToMs: Long,
    ): Flow<Int>

    /**
     * Live events of every tracker in the same local-day window as [observeCountInLocalRange], newest
     * first (ties broken by creation time, then id).
     */
    @Query(
        "SELECT * FROM event WHERE deleted = 0 " +
            "AND timestampUtc >= :localFromMs - 64800000 AND timestampUtc < :localToMs + 64800000 " +
            "AND timestampUtc + utcOffsetMinutes * 60000 >= :localFromMs " +
            "AND timestampUtc + utcOffsetMinutes * 60000 < :localToMs " +
            "ORDER BY timestampUtc DESC, createdAt DESC, id DESC",
    )
    fun observeEventsInLocalRange(
        localFromMs: Long,
        localToMs: Long,
    ): Flow<List<Event>>
}
