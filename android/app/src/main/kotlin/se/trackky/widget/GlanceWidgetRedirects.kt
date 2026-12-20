package se.trackky.widget

import android.content.Context
import androidx.datastore.preferences.core.Preferences
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.state.getAppWidgetState
import androidx.glance.appwidget.state.updateAppWidgetState
import androidx.glance.state.PreferencesGlanceStateDefinition
import se.trackky.data.TrackerRedirects

/** Points every placed widget that shows [fromId] at [toId] instead (a merged-away duplicate tracker). */
class GlanceWidgetRedirects(
    context: Context,
) : TrackerRedirects {
    private val appContext = context.applicationContext

    override suspend fun redirect(
        fromId: String,
        toId: String,
    ) {
        val manager = GlanceAppWidgetManager(appContext)
        for (id in manager.getGlanceIds(TrackerWidget::class.java)) {
            val shown =
                getAppWidgetState<Preferences>(
                    appContext,
                    PreferencesGlanceStateDefinition,
                    id,
                )[WidgetTracker.KEY]
            if (shown == fromId) updateAppWidgetState(appContext, id) { it[WidgetTracker.KEY] = toId }
        }
    }
}
