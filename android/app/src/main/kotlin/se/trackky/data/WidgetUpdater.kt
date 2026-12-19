package se.trackky.data

/**
 * Told by the data layer whenever events or trackers change, so home-screen surfaces can redraw.
 * The app, widget, tile and sync all write through [TrackkyRepository], so one hook covers them all.
 * Implementations must return quickly and never throw.
 */
fun interface WidgetUpdater {
    fun refresh()

    companion object {
        val None = WidgetUpdater { }
    }
}

/** Fans one refresh out to several surfaces (widget, tiles). One failing updater does not block the rest. */
class CompositeUpdater(
    private val updaters: List<WidgetUpdater>,
) : WidgetUpdater {
    override fun refresh() {
        for (u in updaters) {
            try {
                u.refresh()
            } catch (_: RuntimeException) {
                // Updaters must not throw, but a stuck surface must never break a write.
            }
        }
    }
}
