package se.trackky.diagnostics

import java.io.File
import java.io.IOException

/** Where [AsyncLogWriter] puts finished lines. */
fun interface LogSink {
    @Throws(IOException::class)
    fun append(line: String)
}

/**
 * An append-only text log split over two files: `trackky.log` (current) and `trackky.1.log` (previous).
 * When appending would push the current file past half of [maxTotalBytes], the current file replaces the
 * previous one and a fresh file is started, so the total never exceeds [maxTotalBytes]. Not thread-safe:
 * only the writer thread may call [append].
 */
class RollingLogFile(
    val dir: File,
    private val maxTotalBytes: Long = DEFAULT_MAX_TOTAL_BYTES,
) : LogSink {
    val current: File = File(dir, CURRENT_NAME)
    val previous: File = File(dir, PREVIOUS_NAME)

    private val perFile = maxTotalBytes / 2

    /** Existing log files, oldest first. */
    fun files(): List<File> = listOf(previous, current).filter { it.isFile }

    @Throws(IOException::class)
    override fun append(line: String) {
        dir.mkdirs()
        val bytes = (line + "\n").toByteArray(Charsets.UTF_8)
        val clipped = if (bytes.size > perFile) bytes.copyOf(perFile.toInt()) else bytes
        if (current.length() + clipped.size > perFile) {
            previous.delete()
            if (current.exists() && !current.renameTo(previous)) throw IOException("cannot rotate ${current.name}")
        }
        current.appendBytes(clipped)
    }

    companion object {
        const val CURRENT_NAME = "trackky.log"
        const val PREVIOUS_NAME = "trackky.1.log"
        const val DEFAULT_MAX_TOTAL_BYTES = 1_000_000L
    }
}
