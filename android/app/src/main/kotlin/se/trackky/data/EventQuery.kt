package se.trackky.data

/**
 * Which live events the History screen shows: [trackerIds] (empty means every tracker, archived ones
 * included) within [fromMs]..[toMs] (epoch ms, both inclusive, null is open on that side).
 */
data class EventQuery(
    val trackerIds: Set<String> = emptySet(),
    val fromMs: Long? = null,
    val toMs: Long? = null,
)
