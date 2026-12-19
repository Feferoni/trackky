package se.trackky

import java.time.Instant
import java.time.ZoneId

/** A clock that only moves when told to; keeps tests independent of the real date and time zone. */
class FakeClock(
    private var instant: Instant,
    private var zone: ZoneId,
) : Clock {
    override fun now(): Instant = instant

    override fun zone(): ZoneId = zone

    fun set(instant: Instant) {
        this.instant = instant
    }

    fun setZone(zone: ZoneId) {
        this.zone = zone
    }
}
