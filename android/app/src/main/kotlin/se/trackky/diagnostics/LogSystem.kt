package se.trackky.diagnostics

import android.content.Context
import se.trackky.Clock
import timber.log.Timber
import java.io.File

/** The process-wide logging setup: file, writer, trees and the crash handler. */
class LogSystem(
    val dir: File,
    val clock: Clock,
) {
    val file = RollingLogFile(dir)
    val writer = AsyncLogWriter(file)

    /** Plants the trees. Debug: Logcat (everything) plus the file. Release: file at INFO+, Logcat at WARN+. */
    fun install(debug: Boolean) {
        Timber.plant(if (debug) Timber.DebugTree() else LogcatWarnTree())
        Timber.plant(FileLogTree(writer, clock))
        CrashHandler.install(writer, clock)
    }

    companion object {
        fun logsDir(context: Context) = File(context.filesDir, "logs")
    }
}
