package se.trackky.diagnostics

import android.util.Log
import se.trackky.Clock
import timber.log.Timber
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/**
 * Timber tree that writes `2026-12-19T12:00:00.123Z I/Tag message` lines (redacted) to [writer].
 * A multi-line message (a stack trace) keeps its extra lines, each indented with a tab, so every entry
 * starts on a line with a timestamp. Messages below [minPriority] are skipped.
 */
class FileLogTree(
    private val writer: AsyncLogWriter,
    private val clock: Clock,
    private val minPriority: Int = Log.INFO,
) : Timber.DebugTree() {
    override fun isLoggable(
        tag: String?,
        priority: Int,
    ) = priority >= minPriority

    override fun log(
        priority: Int,
        tag: String?,
        message: String,
        t: Throwable?,
    ) {
        writer.write(LogFormat.line(clock, priority, tag, message))
    }
}

/** Only warnings and errors reach Logcat in release builds, redacted. */
class LogcatWarnTree : Timber.DebugTree() {
    override fun isLoggable(
        tag: String?,
        priority: Int,
    ) = priority >= Log.WARN

    override fun log(
        priority: Int,
        tag: String?,
        message: String,
        t: Throwable?,
    ) {
        Log.println(priority, tag ?: "trackky", Redaction.redact(message))
    }
}

object LogFormat {
    private val time = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'").withZone(ZoneOffset.UTC)

    fun levelChar(priority: Int): Char =
        when (priority) {
            Log.VERBOSE -> 'V'
            Log.DEBUG -> 'D'
            Log.INFO -> 'I'
            Log.WARN -> 'W'
            Log.ERROR -> 'E'
            else -> 'F'
        }

    fun line(
        clock: Clock,
        priority: Int,
        tag: String?,
        message: String,
    ): String {
        val body = Redaction.redact(message.trimEnd()).replace("\r", "").replace("\n", "\n\t")
        return "${time.format(clock.now())} ${levelChar(priority)}/${tag ?: "-"} $body"
    }
}
