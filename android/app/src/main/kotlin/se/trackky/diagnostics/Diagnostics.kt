package se.trackky.diagnostics

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import se.trackky.Clock
import se.trackky.data.Event
import se.trackky.data.EventDao
import se.trackky.data.TrackerDao
import java.io.File
import java.time.Instant
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

data class DbCounts(
    val trackers: Int,
    val events: Int,
    val unsynced: Int,
)

data class AppInfo(
    val appVersion: String,
    val buildType: String,
    val androidVersion: String,
    val deviceModel: String,
)

/** Lock-screen buttons for the report: no tracker names. */
data class LockScreenStatus(
    val enabled: Boolean,
    val trackersChosen: Int,
    val notificationsGranted: Boolean,
)

data class DiagnosticsSnapshot(
    val app: AppInfo,
    val deviceId: String,
    val counts: DbCounts,
    val unsyncedEvents: List<Event>,
    val lastSync: SyncRecord?,
    val lockScreen: LockScreenStatus = LockScreenStatus(false, 0, false),
    /** The stored time-format choice (`phone`, `h24` or `h12`). */
    val timeFormat: String = "phone",
    /** The stored Settings layout (`tabs` or `list`). */
    val settingsLayout: String = "tabs",
    /** The currency code stamped on new taps (task 043). */
    val currency: String = "",
)

/** What the Diagnostics screen needs; the real one is [DefaultDiagnostics]. */
interface DiagnosticsSource {
    suspend fun snapshot(): DiagnosticsSnapshot

    /** The last [maxLines] lines of the log, oldest first. */
    suspend fun logTail(maxLines: Int = DEFAULT_TAIL_LINES): List<String>

    /** Builds the zip to share (in the app cache) and returns it. */
    suspend fun buildShareZip(): File

    companion object {
        const val DEFAULT_TAIL_LINES = 200
    }
}

/** Counts and the unsynced list, straight from Room. */
class DiagnosticsData(
    private val trackers: TrackerDao,
    private val events: EventDao,
) {
    suspend fun counts() = DbCounts(trackers.count(), events.countLive(), events.countUnsynced())

    suspend fun unsynced(): List<Event> = events.unsynced()
}

class DefaultDiagnostics(
    private val data: DiagnosticsData,
    private val app: AppInfo,
    private val deviceId: DeviceId,
    private val syncLog: SyncLog,
    private val logFile: RollingLogFile,
    private val writer: AsyncLogWriter,
    private val shareDir: File,
    private val clock: Clock,
    private val lockScreen: () -> LockScreenStatus = { LockScreenStatus(false, 0, false) },
    private val timeFormat: () -> String = { "phone" },
    private val settingsLayout: () -> String = { "tabs" },
    private val currency: () -> String = { "" },
) : DiagnosticsSource {
    override suspend fun snapshot(): DiagnosticsSnapshot =
        withContext(Dispatchers.IO) {
            DiagnosticsSnapshot(
                app,
                deviceId.get(),
                data.counts(),
                data.unsynced(),
                syncLog.last.value,
                lockScreen(),
                timeFormat(),
                settingsLayout(),
                currency(),
            )
        }

    override suspend fun logTail(maxLines: Int): List<String> =
        withContext(Dispatchers.IO) {
            writer.flush()
            LogReader.tail(logFile.files(), maxLines)
        }

    override suspend fun buildShareZip(): File =
        withContext(Dispatchers.IO) {
            writer.flush()
            DiagnosticsZip.build(shareDir, logFile.files(), InfoText.format(snapshot(), clock.now()), clock.now())
        }
}

object LogReader {
    fun tail(
        files: List<File>,
        maxLines: Int,
    ): List<String> {
        val lines = files.flatMap { it.readLines() }
        return lines.takeLast(maxLines).map(Redaction::redact)
    }
}

/** The text of `info.txt`. Contains no token and no server address. */
object InfoText {
    fun format(
        s: DiagnosticsSnapshot,
        now: Instant,
    ): String =
        buildString {
            appendLine("generated: $now")
            appendLine("app version: ${s.app.appVersion} (${s.app.buildType})")
            appendLine("android: ${s.app.androidVersion}")
            appendLine("device: ${s.app.deviceModel}")
            appendLine("device id: ${s.deviceId}")
            appendLine("trackers: ${s.counts.trackers}")
            appendLine("events: ${s.counts.events}")
            appendLine("unsynced events: ${s.counts.unsynced}")
            appendLine("lock-screen buttons: ${if (s.lockScreen.enabled) "on" else "off"}")
            appendLine("lock-screen trackers chosen: ${s.lockScreen.trackersChosen}")
            appendLine("notifications granted: ${s.lockScreen.notificationsGranted}")
            appendLine("time format: ${s.timeFormat}")
            appendLine("settings layout: ${s.settingsLayout}")
            appendLine("currency: ${s.currency}")
            appendLine()
            appendLine("last sync:")
            appendLine(s.lastSync?.toDisplayText() ?: "none yet")
        }.let(Redaction::redact)
}

object DiagnosticsZip {
    const val INFO_NAME = "info.txt"

    /**
     * Replaces whatever is in [dir] with a new `trackky-diagnostics-<time>.zip` holding [logFiles]
     * (re-redacted) and `info.txt`.
     */
    fun build(
        dir: File,
        logFiles: List<File>,
        info: String,
        now: Instant,
    ): File {
        dir.mkdirs()
        dir.listFiles()?.forEach { it.delete() }
        val stamp = now.toString().replace(":", "").replace(".", "")
        val zip = File(dir, "trackky-diagnostics-$stamp.zip")
        ZipOutputStream(zip.outputStream().buffered()).use { out ->
            out.putNextEntry(ZipEntry(INFO_NAME))
            out.write(info.toByteArray())
            out.closeEntry()
            for (f in logFiles) {
                out.putNextEntry(ZipEntry(f.name))
                out.write(Redaction.redact(f.readText()).toByteArray())
                out.closeEntry()
            }
        }
        return zip
    }
}

object ShareLogs {
    const val SHARE_DIR = "diag"

    fun authority(context: Context) = "${context.packageName}.diagnostics"

    fun shareDir(context: Context) = File(context.cacheDir, SHARE_DIR)

    /** A chooser that sends [zip] via `ACTION_SEND`; the receiver gets a temporary read grant. */
    fun chooser(
        context: Context,
        zip: File,
        title: String,
    ): Intent {
        val uri = FileProvider.getUriForFile(context, authority(context), zip)
        val send =
            Intent(Intent.ACTION_SEND)
                .setType("application/zip")
                .putExtra(Intent.EXTRA_STREAM, uri)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        return Intent.createChooser(send, title).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
}

/** Placeholder for tests and previews that do not care about diagnostics. */
object EmptyDiagnostics : DiagnosticsSource {
    override suspend fun snapshot() =
        DiagnosticsSnapshot(
            AppInfo("-", "-", "-", "-"),
            "-",
            DbCounts(0, 0, 0),
            emptyList(),
            null,
        )

    override suspend fun logTail(maxLines: Int): List<String> = emptyList()

    override suspend fun buildShareZip(): File = throw UnsupportedOperationException("no diagnostics")
}
