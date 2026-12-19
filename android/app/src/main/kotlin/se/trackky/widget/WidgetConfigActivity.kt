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
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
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

/** Lets the user pick which trackers a widget shows. Started by the launcher when a widget is placed. */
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
            val initial = WidgetSelection.read(prefs) ?: trackers.map { it.id }.toSet()
            setContent {
                TrackkyTheme {
                    Surface(modifier = Modifier.fillMaxSize()) {
                        ConfigScreen(trackers, initial) { save(trackers, it) }
                    }
                }
            }
        }
    }

    private fun save(
        trackers: List<Tracker>,
        selected: Set<String>,
    ) {
        lifecycleScope.launch {
            val glanceId = GlanceAppWidgetManager(this@WidgetConfigActivity).getGlanceIdBy(appWidgetId)
            val stored = WidgetSelection.toStore(selected, trackers.map { it.id })
            updateAppWidgetState(this@WidgetConfigActivity, glanceId) { prefs ->
                if (stored == null) prefs.remove(WidgetSelection.KEY) else prefs[WidgetSelection.KEY] = stored
            }
            TrackkyWidget().update(this@WidgetConfigActivity, glanceId)
            setResult(Activity.RESULT_OK, Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId))
            finish()
        }
    }
}

@Composable
private fun ConfigScreen(
    trackers: List<Tracker>,
    initial: Set<String>,
    onSave: (Set<String>) -> Unit,
) {
    var selected by rememberSaveable { mutableStateOf(initial.toList()) }
    Column(modifier = Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(stringResource(R.string.widget_config_title), style = MaterialTheme.typography.titleLarge)
        if (trackers.isEmpty()) Text(stringResource(R.string.widget_empty))
        LazyColumn(modifier = Modifier.weight(1f)) {
            items(trackers, key = { it.id }) { tracker ->
                val checked = tracker.id in selected
                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .toggleable(
                                value = checked,
                                role = Role.Checkbox,
                                onValueChange = { on ->
                                    selected = if (on) selected + tracker.id else selected - tracker.id
                                },
                            ).padding(vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(checked = checked, onCheckedChange = null)
                    Text(tracker.name, modifier = Modifier.padding(start = 12.dp))
                }
            }
        }
        Button(onClick = { onSave(selected.toSet()) }, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.widget_config_save))
        }
    }
}
