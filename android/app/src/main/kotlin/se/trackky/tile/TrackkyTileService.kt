package se.trackky.tile

import android.app.PendingIntent
import android.content.Intent
import android.graphics.drawable.Icon
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import se.trackky.MainActivity
import se.trackky.R
import se.trackky.TrackkyApp
import se.trackky.icons.CustomIcons
import se.trackky.icons.IconFiles
import se.trackky.icons.TrackerIcons
import timber.log.Timber

/**
 * Shared tile behaviour; one subclass per slot because each tile needs its own manifest entry.
 * Tapping logs without unlocking: logging is harmless, so `unlockAndRun` is deliberately not used.
 */
abstract class TrackkyTileService(
    private val slot: Int,
) : TileService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val handler get() = (application as TrackkyApp).container.tileActionHandler

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    override fun onStartListening() {
        scope.launch { render(handler.model(slot)) }
    }

    override fun onClick() {
        scope.launch {
            val model = handler.model(slot)
            if (model is TileModel.Active) render(handler.onTap(slot)) else openSettings()
        }
    }

    private fun render(model: TileModel) {
        val tile = qsTile ?: return
        when (model) {
            is TileModel.Active -> {
                tile.label = model.name
                tile.subtitle = resources.getQuantityString(R.plurals.tile_subtitle, model.count, model.count)
                tile.icon = iconFor(model)
                tile.state = Tile.STATE_ACTIVE
            }

            TileModel.Unavailable -> {
                tile.label = getString(R.string.tile_unavailable_label)
                tile.subtitle = getString(R.string.tile_unavailable_subtitle)
                tile.icon = Icon.createWithResource(this, TrackerIcons.drawableFor("package_2"))
                tile.state = Tile.STATE_UNAVAILABLE
            }
        }
        tile.updateTile()
    }

    /**
     * An uploaded icon becomes a bitmap icon; Quick Settings draws every tile icon as a single-colour
     * shape, so only its outline (alpha) shows. The bundled vector is the fallback.
     */
    private fun iconFor(model: TileModel.Active): Icon {
        val custom =
            if (CustomIcons.isCustomKey(
                    model.iconKey,
                )
            ) {
                IconFiles.forContext(this).bitmap(model.iconKey)
            } else {
                null
            }
        return if (custom != null) Icon.createWithBitmap(custom) else Icon.createWithResource(this, model.iconRes)
    }

    private fun openSettings() {
        val intent =
            Intent(this, MainActivity::class.java)
                .putExtra(MainActivity.EXTRA_ROUTE, TILE_SETTINGS_ROUTE)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                val pending =
                    PendingIntent.getActivity(
                        this,
                        slot,
                        intent,
                        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                    )
                startActivityAndCollapse(pending)
            } else {
                // Only reached below API 34, where the Intent overload is the only one available.
                @Suppress("DEPRECATION", "StartActivityAndCollapseDeprecated")
                startActivityAndCollapse(intent)
            }
        } catch (e: RuntimeException) {
            Timber.w(e, "tile could not open settings slot=%d", slot)
        }
    }

    companion object {
        /** Mirrors `Routes.TILES`; kept here so the service does not depend on the UI package. */
        const val TILE_SETTINGS_ROUTE = "tiles"
    }
}

class TrackkyTile0 : TrackkyTileService(0)

class TrackkyTile1 : TrackkyTileService(1)

class TrackkyTile2 : TrackkyTileService(2)
