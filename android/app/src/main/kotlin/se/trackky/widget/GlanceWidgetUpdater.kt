package se.trackky.widget

import android.content.Context
import androidx.glance.appwidget.updateAll
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import se.trackky.data.WidgetUpdater
import timber.log.Timber

/** Redraws every placed widget. Fire-and-forget so the repository never waits for the home screen. */
class GlanceWidgetUpdater(
    context: Context,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
) : WidgetUpdater {
    private val appContext = context.applicationContext

    override fun refresh() {
        scope.launch {
            try {
                TrackerWidget().updateAll(appContext)
            } catch (e: Exception) {
                Timber.w(e, "widget refresh failed")
            }
        }
    }
}
