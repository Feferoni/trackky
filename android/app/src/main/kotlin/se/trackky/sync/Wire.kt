package se.trackky.sync

import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import se.trackky.cost.CostJson
import se.trackky.cost.FieldKind
import se.trackky.cost.TrackerField
import se.trackky.data.Event
import se.trackky.data.EventSource
import se.trackky.data.Tracker
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeFormatterBuilder

/** One tracker field on the wire (task 043). */
@Serializable
data class WireField(
    val id: String,
    val name: String,
    val kind: String,
    val value: String,
)

/** The JSON shapes of `backlog/docs/api.md`. Field names are the wire names; `contract/` fixtures pin them. */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class WireTracker(
    val id: String,
    val name: String,
    val icon: String,
    val color: String,
    @SerialName("sort_order") val sortOrder: Int = 0,
    val archived: Boolean = false,
    /** Tombstone; omitted from JSON when false, as in the contract fixtures. */
    @EncodeDefault(EncodeDefault.Mode.NEVER) val deleted: Boolean = false,
    @SerialName("created_at") val createdAt: String,
    @SerialName("updated_at") val updatedAt: String,
    /** Only present in responses. */
    @EncodeDefault(EncodeDefault.Mode.NEVER) @SerialName("device_id") val deviceId: String? = null,
    /** Always sent, `[]` when none (an old client omits the key and the server then keeps the stored fields). */
    val fields: List<WireField> = emptyList(),
    /** The cost formula group, or JSON `null`: always sent, together with [fields]. */
    @SerialName("cost_formula") val costFormula: JsonElement = JsonNull,
)

@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class WireEvent(
    val id: String,
    @SerialName("tracker_id") val trackerId: String,
    @SerialName("timestamp_utc") val timestampUtc: String,
    @SerialName("utc_offset_minutes") val utcOffsetMinutes: Int,
    val source: String,
    val deleted: Boolean = false,
    @SerialName("created_at") val createdAt: String,
    @SerialName("updated_at") val updatedAt: String,
    /** Only present in responses. */
    @EncodeDefault(EncodeDefault.Mode.NEVER) @SerialName("device_id") val deviceId: String? = null,
    /** What the tap cost when logged, in micros; JSON `null` when it had no cost. Set together with [currency]. */
    @SerialName("cost_micros") val costMicros: Long? = null,
    val currency: String? = null,
)

@Serializable
data class SyncRequest(
    @SerialName("device_id") val deviceId: String,
    val trackers: List<WireTracker>,
    val events: List<WireEvent>,
    val since: String? = null,
)

@Serializable
data class Changes(
    val trackers: List<WireTracker>,
    val events: List<WireEvent>,
)

@Serializable
data class SyncResponse(
    @SerialName("accepted_event_ids") val acceptedEventIds: List<String>,
    @SerialName("accepted_tracker_ids") val acceptedTrackerIds: List<String>,
    val changes: Changes,
    val cursor: String,
    @SerialName("has_more") val hasMore: Boolean,
    @SerialName("server_time") val serverTime: String,
    @SerialName("request_id") val requestId: String,
)

@Serializable
data class ApiFieldError(
    val field: String,
    val message: String,
)

@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class ApiError(
    val error: String,
    val code: String,
    @SerialName("request_id") val requestId: String,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val details: List<ApiFieldError>? = null,
)

@Serializable
data class HealthCounts(
    val trackers: Int,
    val events: Int,
    @SerialName("sync_log") val syncLog: Int,
)

@Serializable
data class Health(
    val status: String,
    val version: String,
    val commit: String,
    @SerialName("schema_version") val schemaVersion: Int,
    @SerialName("db_ok") val dbOk: Boolean,
    val counts: HealthCounts,
)

/** A response that is valid JSON but not what the API promises (bad timestamp, unknown source, ...). */
class MalformedResponseException(
    message: String,
    cause: Throwable? = null,
) : Exception(message, cause)

object Wire {
    val json: Json =
        Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
            explicitNulls = true
        }

    /** `2026-12-18T07:15:30.123Z`: UTC, always `Z`, exactly 3 fractional digits. */
    private val timestampFormat: DateTimeFormatter =
        DateTimeFormatterBuilder().appendInstant(3).toFormatter()

    fun formatTime(epochMs: Long): String = timestampFormat.format(Instant.ofEpochMilli(epochMs))

    fun parseTime(text: String): Long =
        try {
            Instant.parse(text).toEpochMilli()
        } catch (e: java.time.format.DateTimeParseException) {
            throw MalformedResponseException("bad timestamp", e)
        }

    private const val RGB_MASK = 0xFFFFFF
    private const val OPAQUE = 0xFF000000.toInt()
    private const val HEX_RADIX = 16

    fun formatColor(argb: Int): String = "#%06X".format(argb and RGB_MASK)

    fun parseColor(text: String): Int {
        val rgb =
            if (text.length == 7 && text[0] == '#') text.substring(1).toIntOrNull(HEX_RADIX) else null
        return OPAQUE or (rgb ?: throw MalformedResponseException("bad color"))
    }

    fun toWire(t: Tracker) =
        WireTracker(
            id = t.id,
            name = t.name,
            icon = t.icon,
            color = formatColor(t.color),
            sortOrder = t.sortOrder,
            archived = t.archived,
            deleted = t.deleted,
            createdAt = formatTime(t.createdAt),
            updatedAt = formatTime(t.updatedAt),
            fields = t.fields.map { WireField(it.id, it.name, it.kind.wireName, it.value) },
            costFormula = CostJson.formulaToElement(t.costFormula),
        )

    fun toWire(e: Event) =
        WireEvent(
            id = e.id,
            trackerId = e.trackerId,
            timestampUtc = formatTime(e.timestampUtc),
            utcOffsetMinutes = e.utcOffsetMinutes,
            source = e.source,
            deleted = e.deleted,
            createdAt = formatTime(e.createdAt),
            updatedAt = formatTime(e.updatedAt),
            costMicros = e.costMicros,
            currency = e.currency,
        )

    fun toLocal(t: WireTracker) =
        Tracker(
            id = t.id,
            name = t.name,
            icon = t.icon,
            color = parseColor(t.color),
            sortOrder = t.sortOrder,
            archived = t.archived,
            deleted = t.deleted,
            createdAt = parseTime(t.createdAt),
            updatedAt = parseTime(t.updatedAt),
            fields = t.fields.map { toLocal(it) },
            costFormula =
                if (t.costFormula is JsonNull) {
                    null
                } else {
                    CostJson.formulaFromJson(t.costFormula) ?: throw MalformedResponseException("bad cost formula")
                },
        )

    private fun toLocal(f: WireField) =
        TrackerField(
            f.id,
            f.name,
            FieldKind.fromWireName(f.kind) ?: throw MalformedResponseException("unknown field kind"),
            f.value,
        )

    /** Pulled events are, by definition, already on the server: `synced = true`. */
    fun toLocal(e: WireEvent): Event {
        val source =
            try {
                EventSource.fromWireName(e.source)
            } catch (ex: IllegalArgumentException) {
                throw MalformedResponseException("unknown event source", ex)
            }
        return Event(
            id = e.id,
            trackerId = e.trackerId,
            timestampUtc = parseTime(e.timestampUtc),
            utcOffsetMinutes = e.utcOffsetMinutes,
            source = source.wireName,
            deleted = e.deleted,
            synced = true,
            createdAt = parseTime(e.createdAt),
            updatedAt = parseTime(e.updatedAt),
            costMicros = e.costMicros,
            currency = e.currency,
        )
    }
}
