package se.trackky.tile

import android.content.ComponentName
import android.content.Context
import android.service.quicksettings.TileService
import se.trackky.data.WidgetUpdater
import timber.log.Timber

/** Asks the system to rebind every tile slot so it re-reads its state, e.g. after a count changed elsewhere. */
class TileUpdater(
    context: Context,
) : WidgetUpdater {
    private val appContext = context.applicationContext

    override fun refresh() {
        for (slot in TileSlots.all) {
            try {
                TileService.requestListeningState(appContext, ComponentName(appContext, serviceClass(slot)))
            } catch (e: RuntimeException) {
                Timber.w(e, "tile refresh failed slot=%d", slot)
            }
        }
    }

    private fun serviceClass(slot: Int): Class<out TileService> =
        when (slot) {
            0 -> TrackkyTile0::class.java
            1 -> TrackkyTile1::class.java
            else -> TrackkyTile2::class.java
        }
}
