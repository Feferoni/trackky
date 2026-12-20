package se.trackky.data

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.TypeConverter
import se.trackky.cost.CostJson
import se.trackky.cost.FormulaGroup
import se.trackky.cost.TrackerField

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
    /** The user's own fields (task 043), at most 10. */
    @ColumnInfo(defaultValue = "'[]'") val fields: List<TrackerField> = emptyList(),
    /** How the cost per tap is worked out from [fields]; null = no cost. */
    val costFormula: FormulaGroup? = null,
)

/** Room stores the fields and the cost formula as the same JSON text the sync API carries. */
class CostConverters {
    @TypeConverter
    fun fieldsToText(fields: List<TrackerField>): String = CostJson.fieldsToText(fields)

    @TypeConverter
    fun fieldsFromText(text: String): List<TrackerField> = CostJson.fieldsFromText(text)

    @TypeConverter
    fun formulaToText(formula: FormulaGroup?): String? = CostJson.formulaToText(formula)

    @TypeConverter
    fun formulaFromText(text: String?): FormulaGroup? = CostJson.formulaFromText(text)
}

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
    /**
     * What this tap cost when it was logged, in 1/1,000,000 of the currency unit; null when the tracker had no
     * cost formula or it could not be computed. Never recomputed: a price change affects new taps only.
     */
    val costMicros: Long? = null,
    /** ISO 4217 code of [costMicros]; null exactly when [costMicros] is. */
    val currency: String? = null,
)
