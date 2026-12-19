package se.trackky.diagnostics

import android.util.Log
import se.trackky.Clock

/**
 * Records an uncaught exception's stack trace in the log, flushes the writer, then hands the exception
 * to [previous] (the system's handler, which kills the process).
 */
class CrashHandler(
    private val writer: AsyncLogWriter,
    private val clock: Clock,
    private val previous: Thread.UncaughtExceptionHandler?,
) : Thread.UncaughtExceptionHandler {
    override fun uncaughtException(
        thread: Thread,
        throwable: Throwable,
    ) {
        try {
            val trace = throwable.stackTraceToString()
            writer.write(LogFormat.line(clock, Log.ERROR, "Crash", "uncaught exception in ${thread.name}\n$trace"))
            writer.flush()
        } catch (_: Throwable) {
            // Never let logging hide the crash from the previous handler.
        }
        previous?.uncaughtException(thread, throwable)
    }

    companion object {
        fun install(
            writer: AsyncLogWriter,
            clock: Clock,
        ) {
            Thread.setDefaultUncaughtExceptionHandler(
                CrashHandler(writer, clock, Thread.getDefaultUncaughtExceptionHandler()),
            )
        }
    }
}
