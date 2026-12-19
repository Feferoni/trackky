package se.trackky

import java.time.Instant
import java.time.ZoneId

/** Source of "now" and the device zone. Inject it; never call the system clock directly in logic. */
interface Clock {
    fun now(): Instant

    fun zone(): ZoneId
}

object SystemClock : Clock {
    override fun now(): Instant = Instant.now()

    override fun zone(): ZoneId = ZoneId.systemDefault()
}
