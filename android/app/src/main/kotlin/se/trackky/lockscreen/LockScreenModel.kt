package se.trackky.lockscreen

import kotlinx.coroutines.flow.first
import se.trackky.Clock
import se.trackky.data.TrackkyData
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** One button of the lock-screen notification. */
data class LockScreenButton(
    val trackerId: String,
    val name: String,
    val icon: String,
    val color: Int,
    val count: Int,
    /** When the tracker was last tapped today, or null when it was not. */
    val lastMs: Long?,
    val checked: Boolean,
)

data class LockScreenModel(
    val buttons: List<LockScreenButton>,
    val showCounts: Boolean,
    val zone: ZoneId,
)

/** The one place the notification's "last 14:32" text is made, so a time-format setting only changes this. */
object LockScreenTime {
    private val hhmm = DateTimeFormatter.ofPattern("HH:mm")

    fun format(
        at: Instant,
        zone: ZoneId,
    ): String = hhmm.format(at.atZone(zone))
}

object LockScreenModels {
    /**
     * The buttons for the chosen trackers that are still live (not archived, not deleted), in the chosen order,
     * or null when none is left. [checkedId] is the tracker whose button shows the check mark right now.
     */
    suspend fun load(
        data: TrackkyData,
        settings: LockScreenSettings,
        clock: Clock,
        checkedId: String? = null,
    ): LockScreenModel? {
        val today = data.todayEvents().first().groupBy { it.trackerId }
        val buttons =
            settings.trackerIds.mapNotNull { id ->
                val tracker = data.tracker(id)?.takeUnless { it.archived } ?: return@mapNotNull null
                val events = today[id].orEmpty()
                LockScreenButton(
                    id,
                    tracker.name,
                    tracker.icon,
                    tracker.color,
                    events.size,
                    events.maxOfOrNull { it.timestampUtc },
                    checked = id == checkedId,
                )
            }
        if (buttons.isEmpty()) return null
        return LockScreenModel(buttons, settings.showCounts, clock.zone())
    }
}
