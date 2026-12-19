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
