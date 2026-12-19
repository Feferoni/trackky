package se.trackky.diagnostics

import android.util.Log
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import se.trackky.FakeClock
import timber.log.Timber
import java.time.Instant
import java.time.ZoneOffset
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
class LogWritingTest {
    @get:Rule val tmp = TemporaryFolder()

    private val clock = FakeClock(Instant.parse("2026-12-19T12:00:00.123Z"), ZoneOffset.UTC)

    @Test
    fun rotation_keepsTotalUnderLimit_andKeepsNewestLines() {
        val log = RollingLogFile(tmp.newFolder("logs"), maxTotalBytes = 1000)
        val line = "x".repeat(99) // 100 bytes with the newline
        for (i in 0 until 30) log.append(i.toString().padStart(2, '0') + line.drop(2))
        assertEquals(2, log.files().size)
        val total = log.files().sumOf { it.length() }
        assertTrue("total $total", total <= 1000)
        val lines = log.files().flatMap { it.readLines() }
        assertEquals("29", lines.last().take(2))
        assertTrue(log.previous.length() > 0 && log.current.length() > 0)
        // The oldest lines are gone.
        assertFalse(lines.any { it.startsWith("00") })
    }

    @Test
    fun rotation_clipsAnOversizedLine() {
        val log = RollingLogFile(tmp.newFolder("logs"), maxTotalBytes = 1000)
        log.append("y".repeat(5000))
        assertTrue(log.files().sumOf { it.length() } <= 1000)
    }

    @Test
    fun writer_writesInOrder_andFlushWaits() {
        val log = RollingLogFile(tmp.newFolder("logs"))
        val writer = AsyncLogWriter(log)
        for (i in 0 until 50) writer.write("line $i")
        assertTrue(writer.flush())
        assertEquals((0 until 50).map { "line $it" }, log.current.readLines())
    }

    @Test
    fun writer_dropsWithCounterInsteadOfGrowing() {
        val gate = CountDownLatch(1)
        val written = mutableListOf<String>()
        val writer =
            AsyncLogWriter(
                LogSink {
                    gate.await(5, TimeUnit.SECONDS)
                    synchronized(written) { written += it }
                },
                capacity = 2,
            )
        // The worker takes the first line and blocks in the sink; two more fit in the queue.
        writer.write("a")
        Thread.sleep(0) // no timing dependence: the queue bound below holds either way
        repeat(20) { writer.write("b$it") }
        assertTrue("dropped=${writer.dropped}", writer.dropped >= 17)
        gate.countDown()
        assertTrue(writer.flush())
        writer.write("after")
        assertTrue(writer.flush())
        synchronized(written) {
            assertTrue(written.any { it.contains("log lines dropped") })
            assertEquals("after", written.last())
            assertTrue(written.size < 20)
        }
    }

    @Test
    fun writer_survivesSinkFailures() {
        val writer = AsyncLogWriter(LogSink { throw java.io.IOException("disk full") })
        writer.write("a")
        assertTrue(writer.flush())
        assertEquals(1, writer.writeFailures)
    }

    @Test
    fun tree_formatsAndRedacts_andFiltersBelowInfo() {
        val log = RollingLogFile(tmp.newFolder("logs"))
        val writer = AsyncLogWriter(log)
        val tree = FileLogTree(writer, clock)
        val token = "q3J8xk2Vn0Zt_wP9aLm4Yc7DfEhGbR1uSoIjKX6TvNA"
        Timber.plant(tree)
        try {
            Timber.tag("Net").i("sent Authorization: Bearer %s", token)
            Timber.tag("Net").d("debug is skipped")
            Timber.tag("Net").e(IllegalStateException("bad token=$token"), "failed")
        } finally {
            Timber.uproot(tree)
        }
        writer.flush()
        val text = log.current.readText()
        assertTrue(text, text.startsWith("2026-12-19T12:00:00.123Z I/Net sent Authorization: [REDACTED]\n"))
        assertFalse(text.contains("debug is skipped"))
        assertFalse(text.contains(token))
        assertTrue(text.contains("E/Net failed\n\tjava.lang.IllegalStateException: bad token=[REDACTED]"))
    }

    @Test
    fun crashHandler_writesTraceThenChains() {
        val log = RollingLogFile(tmp.newFolder("logs"))
        val writer = AsyncLogWriter(log)
        val order = mutableListOf<String>()
        var seen: Throwable? = null
        val previous =
            Thread.UncaughtExceptionHandler { _, e ->
                // By the time the previous handler runs, the trace is already on disk.
                order += if (log.current.readText().contains("boom token=[REDACTED]")) "written" else "missing"
                order += "chained"
                seen = e
            }
        val handler = CrashHandler(writer, clock, previous)
        val boom = RuntimeException("boom token=abc123")
        handler.uncaughtException(Thread.currentThread(), boom)
        assertEquals(listOf("written", "chained"), order)
        assertEquals(boom, seen)
        val text = log.current.readText()
        assertTrue(text, text.contains("${LogFormat.levelChar(Log.ERROR)}/Crash uncaught exception"))
        assertTrue(text.contains("RuntimeException"))
        assertTrue(text.contains("LogWritingTest"))
    }

    @Test
    fun crashHandler_chainsEvenWhenLoggingFails() {
        val writer = AsyncLogWriter(LogSink { throw java.io.IOException("x") })
        var chained = false
        val handler = CrashHandler(writer, clock) { _, _ -> chained = true }
        handler.uncaughtException(Thread.currentThread(), RuntimeException("x"))
        assertTrue(chained)
    }
}
