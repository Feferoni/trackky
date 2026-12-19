package se.trackky.diagnostics

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import timber.log.Timber
import java.io.File
import java.io.IOException
import java.time.Instant
import java.util.Properties

enum class SyncOutcome { SUCCESS, OFFLINE, UNAUTHORIZED, REJECTED, SERVER_ERROR, ERROR, PERMISSION_DENIED }

/** One sync attempt, as the sync task (010) reports it. No secrets: [message] is redacted on the way in. */
data class SyncRecord(
    val at: Instant,
    /** The `X-Request-ID` sent with the request; null when the request never left the device. */
    val requestId: String?,
    val outcome: SyncOutcome,
    /** Exception class or API error `code` (for example `unauthorized`); null on success. */
    val errorClass: String? = null,
    val httpStatus: Int? = null,
    val pushedEvents: Int = 0,
    val pulledEvents: Int = 0,
    val pulledTrackers: Int = 0,
    val durationMs: Long = 0,
    val message: String? = null,
) {
    /** The structured log line body, `key=value` pairs. */
    fun toLogLine(): String =
        buildString {
            append("sync req=").append(requestId ?: "-")
            append(" outcome=").append(outcome.name.lowercase())
            append(" status=").append(httpStatus ?: "-")
            append(" error=").append(errorClass ?: "-")
            append(" pushed=").append(pushedEvents)
            append(" pulled_events=").append(pulledEvents)
            append(" pulled_trackers=").append(pulledTrackers)
            append(" ms=").append(durationMs)
            if (message != null) append(" msg=").append(message.replace('\n', ' '))
        }

    /** All fields, one per line, for the Diagnostics screen and `info.txt`. */
    fun toDisplayText(): String =
        listOf(
            "time: $at",
            "request id: ${requestId ?: "-"}",
            "outcome: ${outcome.name.lowercase()}",
            "error: ${errorClass ?: "-"}",
            "http status: ${httpStatus ?: "-"}",
            "events pushed: $pushedEvents",
            "events pulled: $pulledEvents",
            "trackers pulled: $pulledTrackers",
            "duration: $durationMs ms",
            "message: ${message ?: "-"}",
        ).joinToString("\n")
}

/** Where the most recent [SyncRecord] lives; Diagnostics reads it, [SyncLog] writes it. */
interface LastSyncStore {
    val last: StateFlow<SyncRecord?>

    fun save(record: SyncRecord)
}

class InMemoryLastSyncStore(
    initial: SyncRecord? = null,
) : LastSyncStore {
    private val state = MutableStateFlow(initial)
    override val last: StateFlow<SyncRecord?> = state.asStateFlow()

    override fun save(record: SyncRecord) {
        state.value = record
    }
}

/** Keeps the last record in [file] (under `logs/`, which is excluded from backups) so it survives restarts. */
class FileLastSyncStore(
    private val file: File,
) : LastSyncStore {
    private val state = MutableStateFlow(load())
    override val last: StateFlow<SyncRecord?> = state.asStateFlow()

    override fun save(record: SyncRecord) {
        state.value = record
        val p = Properties()
        p["at"] = record.at.toString()
        record.requestId?.let { p["requestId"] = it }
        p["outcome"] = record.outcome.name
        record.errorClass?.let { p["errorClass"] = it }
        record.httpStatus?.let { p["httpStatus"] = it.toString() }
        p["pushedEvents"] = record.pushedEvents.toString()
        p["pulledEvents"] = record.pulledEvents.toString()
        p["pulledTrackers"] = record.pulledTrackers.toString()
        p["durationMs"] = record.durationMs.toString()
        record.message?.let { p["message"] = it }
        try {
            file.parentFile?.mkdirs()
            file.outputStream().use { p.store(it, null) }
        } catch (_: IOException) {
            // The in-memory value still serves the screen; losing persistence is not worth failing a sync.
        }
    }

    private fun load(): SyncRecord? =
        try {
            val p = Properties().also { props -> file.inputStream().use { props.load(it) } }
            SyncRecord(
                at = Instant.parse(p.getProperty("at")),
                requestId = p.getProperty("requestId"),
                outcome = SyncOutcome.valueOf(p.getProperty("outcome")),
                errorClass = p.getProperty("errorClass"),
                httpStatus = p.getProperty("httpStatus")?.toInt(),
                pushedEvents = p.getProperty("pushedEvents").toInt(),
                pulledEvents = p.getProperty("pulledEvents").toInt(),
                pulledTrackers = p.getProperty("pulledTrackers").toInt(),
                durationMs = p.getProperty("durationMs").toLong(),
                message = p.getProperty("message"),
            )
        } catch (_: Exception) {
            null
        }
}

/**
 * The facade the sync task calls: `container.syncLog.record(SyncRecord(...))` after every attempt.
 * It writes one structured Timber line (INFO on success, WARN otherwise) and stores the record as the
 * "last sync result".
 */
class SyncLog(
    private val store: LastSyncStore,
) {
    val last: StateFlow<SyncRecord?> get() = store.last

    fun record(record: SyncRecord) {
        val safe = record.copy(message = record.message?.let(Redaction::redact))
        store.save(safe)
        if (safe.outcome == SyncOutcome.SUCCESS) {
            Timber.tag("Sync").i(safe.toLogLine())
        } else {
            Timber.tag("Sync").w(safe.toLogLine())
        }
    }
}
