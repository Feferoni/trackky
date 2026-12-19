package se.trackky.diagnostics

import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/**
 * Hands lines to a single daemon thread that appends them to [sink]. [write] never blocks and never
 * throws: when the bounded queue is full the line is dropped and counted, and the next line that is
 * written is preceded by a marker saying how many were lost. [flush] waits until everything queued so
 * far is on disk (used by the crash handler and before reading the log).
 */
class AsyncLogWriter(
    private val sink: LogSink,
    capacity: Int = DEFAULT_CAPACITY,
) {
    private sealed interface Item {
        class Line(
            val text: String,
        ) : Item

        class Flush(
            val done: CountDownLatch,
        ) : Item
    }

    private val queue = LinkedBlockingQueue<Item>(capacity)
    private val droppedPending = AtomicLong()
    private val droppedTotal = AtomicLong()
    private val failedWrites = AtomicLong()

    /** Lines lost because the queue was full, since start. */
    val dropped: Long get() = droppedTotal.get()

    /** Lines lost because the disk write failed, since start. */
    val writeFailures: Long get() = failedWrites.get()

    private val thread =
        Thread({ run() }, "trackky-log").apply {
            isDaemon = true
            priority = Thread.MIN_PRIORITY
            start()
        }

    fun write(line: String) {
        if (!queue.offer(Item.Line(line))) {
            droppedPending.incrementAndGet()
            droppedTotal.incrementAndGet()
        }
    }

    /** Blocks up to [timeoutMs] until the queue is drained; true when it was. */
    fun flush(timeoutMs: Long = DEFAULT_FLUSH_TIMEOUT_MS): Boolean {
        val latch = CountDownLatch(1)
        if (!queue.offer(Item.Flush(latch), timeoutMs, TimeUnit.MILLISECONDS)) return false
        return latch.await(timeoutMs, TimeUnit.MILLISECONDS)
    }

    private fun run() {
        while (true) {
            when (val item: Item = queue.take()) {
                is Item.Line -> append(item.text)
                is Item.Flush -> item.done.countDown()
            }
        }
    }

    private fun append(text: String) {
        val lost = droppedPending.getAndSet(0)
        try {
            if (lost > 0) sink.append("-- $lost log lines dropped (queue full) --")
            sink.append(text)
        } catch (_: java.io.IOException) {
            failedWrites.incrementAndGet()
        }
    }

    companion object {
        const val DEFAULT_CAPACITY = 1000
        const val DEFAULT_FLUSH_TIMEOUT_MS = 2000L
    }
}
