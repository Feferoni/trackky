package se.trackky.widget

import android.app.Activity
import android.appwidget.AppWidgetManager
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.datastore.preferences.core.Preferences
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.state.getAppWidgetState
import androidx.glance.appwidget.state.updateAppWidgetState
import androidx.glance.state.PreferencesGlanceStateDefinition
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import se.trackky.R
import se.trackky.TrackkyApp
import se.trackky.data.Tracker
import se.trackky.ui.theme.TrackkyTheme
import timber.log.Timber

/** Lets the user pick the tracker a widget shows. Started by the launcher when a widget is placed or reconfigured. */
class WidgetConfigActivity : ComponentActivity() {
    private var appWidgetId = AppWidgetManager.INVALID_APPWIDGET_ID

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setResult(Activity.RESULT_CANCELED)
        appWidgetId =
            intent?.extras?.getInt(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
                ?: AppWidgetManager.INVALID_APPWIDGET_ID
        if (appWidgetId == AppWidgetManager.INVALID_APPWIDGET_ID) {
            finish()
            return
        }
        val container = (application as TrackkyApp).container
        lifecycleScope.launch {
            val trackers = container.repository.trackers().first()
            val glanceId = GlanceAppWidgetManager(this@WidgetConfigActivity).getGlanceIdBy(appWidgetId)
            val prefs =
                getAppWidgetState<Preferences>(this@WidgetConfigActivity, PreferencesGlanceStateDefinition, glanceId)
            val current = prefs[WidgetTracker.KEY]
            setContent {
                TrackkyTheme {
                    Surface(modifier = Modifier.fillMaxSize()) {
                        ConfigScreen(trackers, current) { save(it) }
                    }
                }
            }
        }
    }

    private fun save(trackerId: String) {
        lifecycleScope.launch {
            val glanceId = GlanceAppWidgetManager(this@WidgetConfigActivity).getGlanceIdBy(appWidgetId)
            updateAppWidgetState(this@WidgetConfigActivity, glanceId) { it[WidgetTracker.KEY] = trackerId }
            TrackerWidget().update(this@WidgetConfigActivity, glanceId)
            Timber.i("widget configured widget=%d tracker=%s", appWidgetId, trackerId)
            setResult(Activity.RESULT_OK, Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId))
            finish()
        }
    }
}

/** One tap on a row chooses that tracker and finishes. */
@Composable
internal fun ConfigScreen(
    trackers: List<Tracker>,
    current: String?,
    onChoose: (String) -> Unit,
) {
    Column(modifier = Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(stringResource(R.string.widget_config_title), style = MaterialTheme.typography.titleLarge)
        LazyColumn(modifier = Modifier.weight(1f)) {
            items(trackers, key = { it.id }) { tracker ->
                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .selectable(
                                selected = tracker.id == current,
                                role = Role.RadioButton,
                                onClick = { onChoose(tracker.id) },
                            ).padding(vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(selected = tracker.id == current, onClick = null)
                    Text(tracker.name, modifier = Modifier.padding(start = 12.dp))
                }
            }
        }
    }
}
