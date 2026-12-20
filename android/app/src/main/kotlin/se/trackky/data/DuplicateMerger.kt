package se.trackky.data

import se.trackky.Clock
import timber.log.Timber

/** One duplicate that was folded into [keptId]: its [events] (live and soft-deleted) moved over. */
data class MergedTracker(
    val removedId: String,
    val keptId: String,
    val events: Int,
)

/**
 * Re-points things that live outside the database (home-screen widgets, Quick Settings tile slots) from a
 * tracker that is about to be merged away to the one that stays.
 */
fun interface TrackerRedirects {
    suspend fun redirect(
        fromId: String,
        toId: String,
    )

    companion object {
        val None = TrackerRedirects { _, _ -> }
    }
}

/** Runs several [TrackerRedirects]; one failing does not stop the rest. */
class CompositeRedirects(
    private val all: List<TrackerRedirects>,
) : TrackerRedirects {
    override suspend fun redirect(
        fromId: String,
        toId: String,
    ) {
        for (r in all) {
            try {
                r.redirect(fromId, toId)
            } catch (e: Exception) {
                Timber.w(e, "redirect %s -> %s failed", fromId, toId)
            }
        }
    }
}

/**
 * Keeps names unique among live trackers (task 040). A name is compared with [TrackerRules.nameKey];
 * archived trackers count, tombstones do not. In each group of live trackers sharing a name the one with the
 * earliest `createdAt` (then the lowest `id`) stays, so every device keeps the same one. The others are
 * tombstoned and all their events move to the kept tracker (and are flagged for sync). Running it again
 * finds nothing to do.
 */
class DuplicateMerger(
    private val dao: SyncDao,
    private val clock: Clock,
    private val redirects: TrackerRedirects = TrackerRedirects.None,
) {
    /**
     * Merges every group of same-named live trackers. [requestId] is the sync request that brought the
     * clash in (null at app start); it only goes to the log. Returns what was merged, empty if nothing.
     */
    suspend fun run(requestId: String? = null): List<MergedTracker> {
        // Widgets and tile slots are re-pointed first: the kept tracker survives this run, so if the process
        // dies before the transaction below they still point at a live tracker, never at a tombstone.
        for ((removed, kept) in dao.duplicatePlan()) redirects.redirect(removed, kept)
        val merged = dao.mergeDuplicateNames(clock.now().toEpochMilli())
        for (m in merged) {
            Timber.i(
                "merged duplicate tracker removed=%s kept=%s events=%d request=%s",
                m.removedId,
                m.keptId,
                m.events,
                requestId ?: "-",
            )
        }
        return merged
    }
}
