package se.trackky.lockscreen

import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import se.trackky.R
import se.trackky.data.TrackkyData
import se.trackky.icons.TrackerIcon

class LockScreenServices(
    val store: LockScreenStore,
    val permission: NotificationPermission,
    val onChanged: () -> Unit = {},
)

@Composable
fun LockScreenSettingsRoute(
    data: TrackkyData,
    services: LockScreenServices,
) {
    val vm: LockScreenSettingsViewModel =
        viewModel(
            factory =
                LockScreenSettingsViewModel.factory(
                    data,
                    services.store,
                    services.permission,
                    services.onChanged,
                ),
        )
    val state by vm.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val launcher =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission(), vm::onPermissionResult)
    LaunchedEffect(state.permissionRequest) {
        if (state.permissionRequest) {
            vm.onPermissionRequestLaunched()
            launcher.launch(AndroidNotificationPermission.PERMISSION)
        }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { vm.onResume() }
    LockScreenSettingsScreen(
        state = state,
        actions =
            LockScreenActions(
                onEnabled = vm::onEnabled,
                onShowCounts = vm::onShowCounts,
                onAdd = vm::add,
                onRemove = vm::remove,
                onMoveUp = vm::moveUp,
                onMoveDown = vm::moveDown,
                onOpenNotificationSettings = { openNotificationSettings(context) },
            ),
    )
}

private fun openNotificationSettings(context: Context) {
    context.startActivity(
        Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
            .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
    )
}

class LockScreenActions(
    val onEnabled: (Boolean) -> Unit = {},
    val onShowCounts: (Boolean) -> Unit = {},
    val onAdd: (String) -> Unit = {},
    val onRemove: (String) -> Unit = {},
    val onMoveUp: (String) -> Unit = {},
    val onMoveDown: (String) -> Unit = {},
    val onOpenNotificationSettings: () -> Unit = {},
)

@Composable
fun LockScreenSettingsScreen(
    state: LockScreenState,
    actions: LockScreenActions,
) {
    Column(
        modifier =
            Modifier
                .padding(horizontal = 16.dp, vertical = 8.dp)
                .verticalScroll(rememberScrollState())
                .testTag("lockscreen_list"),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(stringResource(R.string.lockscreen_explanation), style = MaterialTheme.typography.bodyMedium)
        SwitchRow(R.string.lockscreen_switch, state.enabled, "lockscreen_enabled", actions.onEnabled)
        if (state.permissionDenied) {
            Text(
                stringResource(R.string.lockscreen_permission_denied),
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.testTag("lockscreen_permission_denied"),
            )
            OutlinedButton(
                onClick = actions.onOpenNotificationSettings,
                modifier = Modifier.testTag("lockscreen_notification_settings"),
            ) {
                Text(stringResource(R.string.lockscreen_open_notification_settings))
            }
        }
        SwitchRow(R.string.lockscreen_counts_switch, state.showCounts, "lockscreen_counts", actions.onShowCounts)
        Text(stringResource(R.string.lockscreen_dismiss_note), style = MaterialTheme.typography.bodySmall)
        Text(stringResource(R.string.lockscreen_chosen_title), style = MaterialTheme.typography.titleMedium)
        if (state.chosen.isEmpty()) {
            Text(stringResource(R.string.lockscreen_none_chosen), modifier = Modifier.testTag("lockscreen_none"))
        }
        state.chosen.forEachIndexed { index, tracker ->
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth().testTag("chosen_${tracker.id}"),
            ) {
                TrackerIcon(tracker.icon, size = 24.dp)
                Text(tracker.name, modifier = Modifier.weight(1f).padding(start = 8.dp))
                TextButton(onClick = {
                    actions.onMoveUp(tracker.id)
                }, enabled = index > 0, modifier = Modifier.testTag("up_${tracker.id}")) {
                    Text(stringResource(R.string.lockscreen_move_up))
                }
                TextButton(
                    onClick = { actions.onMoveDown(tracker.id) },
                    enabled = index < state.chosen.lastIndex,
                    modifier = Modifier.testTag("down_${tracker.id}"),
                ) { Text(stringResource(R.string.lockscreen_move_down)) }
                TextButton(
                    onClick = { actions.onRemove(tracker.id) },
                    modifier = Modifier.testTag("remove_${tracker.id}"),
                ) {
                    Text(stringResource(R.string.lockscreen_remove))
                }
            }
        }
        Text(stringResource(R.string.lockscreen_available_title), style = MaterialTheme.typography.titleMedium)
        if (state.maxReached) {
            Text(
                stringResource(R.string.lockscreen_max_reached),
                modifier = Modifier.testTag("lockscreen_max"),
            )
        }
        state.available.forEach { tracker ->
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                TrackerIcon(tracker.icon, size = 24.dp)
                Text(tracker.name, modifier = Modifier.weight(1f).padding(start = 8.dp))
                TextButton(
                    onClick = { actions.onAdd(tracker.id) },
                    enabled = !state.maxReached,
                    modifier = Modifier.testTag("add_${tracker.id}"),
                ) { Text(stringResource(R.string.lockscreen_add)) }
            }
        }
    }
}

@Composable
private fun SwitchRow(
    label: Int,
    checked: Boolean,
    tag: String,
    onChange: (Boolean) -> Unit,
) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        Text(stringResource(label), modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onChange, modifier = Modifier.testTag(tag))
    }
}
