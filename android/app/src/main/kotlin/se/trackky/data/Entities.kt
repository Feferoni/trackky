package se.trackky.data

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/** Where an event was logged from. Stored as the lowercase [wireName]. */
enum class EventSource(
    val wireName: String,
) {
    APP("app"),
    WIDGET("widget"),
    TILE("tile"),
    NOTIFICATION("notification"),
    ;

    companion object {
        fun fromWireName(name: String): EventSource =
            entries.firstOrNull { it.wireName == name }
                ?: throw IllegalArgumentException("unknown event source: $name")
    }
}

@Entity(tableName = "tracker")
data class Tracker(
    @PrimaryKey val id: String,
    val name: String,
    val icon: String,
    val color: Int,
    val sortOrder: Int,
    val archived: Boolean,
    val createdAt: Long,
    val updatedAt: Long,
    /**
     * Tombstone (api.md "Deleting a tracker"): the tracker and its events are hidden everywhere, the row
     * stays only until the server has acknowledged the deletion. Never reset to false.
     */
    @ColumnInfo(defaultValue = "0") val deleted: Boolean = false,
)

@Entity(
    tableName = "event",
    foreignKeys = [
        ForeignKey(
            entity = Tracker::class,
            parentColumns = ["id"],
            childColumns = ["trackerId"],
        ),
    ],
    indices = [
        Index(value = ["trackerId", "timestampUtc"]),
        Index(value = ["synced"]),
    ],
)
data class Event(
    @PrimaryKey val id: String,
    val trackerId: String,
    /** Epoch milliseconds, UTC. */
    val timestampUtc: Long,
    /** The device's UTC offset at [timestampUtc], in minutes. */
    val utcOffsetMinutes: Int,
    /** An [EventSource.wireName]. */
    val source: String,
    val deleted: Boolean,
    val synced: Boolean,
    val createdAt: Long,
    val updatedAt: Long,
)
