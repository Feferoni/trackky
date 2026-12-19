package se.trackky.tile

import android.app.StatusBarManager
import android.content.ComponentName
import android.content.Context
import android.graphics.drawable.Icon
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import se.trackky.R
import se.trackky.data.TrackkyData
import se.trackky.icons.TrackerIcons
import timber.log.Timber

@Composable
fun TileSettingsRoute(
    data: TrackkyData,
    slots: TileSlotStore,
    onBack: () -> Unit,
    onChanged: () -> Unit = {},
) {
    val vm: TileSettingsViewModel = viewModel(factory = TileSettingsViewModel.factory(data, slots, onChanged))
    val state by vm.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    // Offering a tile directly is only possible from API 33; below that the user adds it by hand.
    val onAdd: ((Int) -> Unit)? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            { slot -> requestAddTile(context, slot) }
        } else {
            null
        }
    TileSettingsScreen(state, onBack, vm::assign, onAdd)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TileSettingsScreen(
    state: TileSettingsState,
    onBack: () -> Unit,
    onAssign: (Int, String?) -> Unit,
    onAddTile: ((Int) -> Unit)?,
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.tiles_title)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(painterResource(R.drawable.ic_ui_arrow_back), stringResource(R.string.trackers_back))
                    }
                },
            )
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier.padding(padding).padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item { Text(stringResource(R.string.tiles_explanation), style = MaterialTheme.typography.bodyMedium) }
            items(state.rows, key = { it.slot }) { row ->
                SlotRow(row, state, onAssign, onAddTile)
            }
        }
    }
}

@Composable
private fun SlotRow(
    row: TileSlotRow,
    state: TileSettingsState,
    onAssign: (Int, String?) -> Unit,
    onAddTile: ((Int) -> Unit)?,
) {
    var open by remember { mutableStateOf(false) }
    Column(modifier = Modifier.fillMaxWidth()) {
        Text(stringResource(R.string.tiles_slot, row.slot + 1), style = MaterialTheme.typography.titleMedium)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Column {
                OutlinedButton(onClick = { open = true }, modifier = Modifier.testTag("slot_${row.slot}")) {
                    Text(row.tracker?.name ?: stringResource(R.string.tiles_not_set))
                }
                DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.tiles_not_set)) },
                        onClick = {
                            open = false
                            onAssign(row.slot, null)
                        },
                    )
                    state.choices.forEach { tracker ->
                        DropdownMenuItem(
                            text = { Text(tracker.name) },
                            onClick = {
                                open = false
                                onAssign(row.slot, tracker.id)
                            },
                        )
                    }
                }
            }
            if (onAddTile != null) {
                TextButton(onClick = { onAddTile(row.slot) }, modifier = Modifier.testTag("add_tile_${row.slot}")) {
                    Text(stringResource(R.string.tiles_add))
                }
            }
        }
    }
}

@RequiresApi(Build.VERSION_CODES.TIRAMISU)
private fun requestAddTile(
    context: Context,
    slot: Int,
) {
    val manager = context.getSystemService(StatusBarManager::class.java) ?: return
    val service =
        when (slot) {
            0 -> TrackkyTile0::class.java
            1 -> TrackkyTile1::class.java
            else -> TrackkyTile2::class.java
        }
    manager.requestAddTileService(
        ComponentName(context, service),
        context.getString(R.string.tiles_slot, slot + 1),
        Icon.createWithResource(context, TrackerIcons.drawableFor("package_2")),
        context.mainExecutor,
    ) { result -> Timber.i("add tile slot=%d result=%d", slot, result) }
}
