package se.trackky.ui.diagnostics

import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import se.trackky.R
import se.trackky.diagnostics.DiagnosticsSource
import se.trackky.diagnostics.ShareLogs
import java.time.Instant

@Composable
fun DiagnosticsRoute(
    source: DiagnosticsSource,
    onBack: () -> Unit,
) {
    val vm: DiagnosticsViewModel = viewModel(factory = DiagnosticsViewModel.factory(source))
    val state by vm.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val failedText = stringResource(R.string.diagnostics_share_failed)
    val chooserTitle = stringResource(R.string.diagnostics_share_title)
    LaunchedEffect(vm) {
        vm.events.collect { event ->
            when (event) {
                is DiagnosticsEvent.ShareReady -> {
                    context.startActivity(ShareLogs.chooser(context, event.zip, chooserTitle))
                }

                DiagnosticsEvent.ShareFailed -> {
                    Toast.makeText(context, failedText, Toast.LENGTH_SHORT).show()
                }
            }
        }
    }
    DiagnosticsScreen(state, onBack, vm::refresh, vm::share)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DiagnosticsScreen(
    state: DiagnosticsState,
    onBack: () -> Unit,
    onRefresh: () -> Unit,
    onShare: () -> Unit,
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.diagnostics_title)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(painterResource(R.drawable.ic_ui_arrow_back), stringResource(R.string.trackers_back))
                    }
                },
            )
        },
    ) { padding ->
        val snap = state.snapshot
        LazyColumn(
            modifier = Modifier.padding(padding).padding(horizontal = 16.dp).testTag("diagnostics_list"),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (snap != null) {
                item {
                    Text(stringResource(R.string.diagnostics_app), style = MaterialTheme.typography.titleMedium)
                    Text(stringResource(R.string.diagnostics_version, snap.app.appVersion, snap.app.buildType))
                    Text(stringResource(R.string.diagnostics_android, snap.app.androidVersion))
                    Text(stringResource(R.string.diagnostics_device, snap.app.deviceModel))
                    Text(stringResource(R.string.diagnostics_device_id, snap.deviceId))
                    Text(
                        stringResource(
                            R.string.diagnostics_counts,
                            snap.counts.trackers,
                            snap.counts.events,
                            snap.counts.unsynced,
                        ),
                    )
                }
                item {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = onShare, enabled = !state.sharing, modifier = Modifier.testTag("share_logs")) {
                            Text(stringResource(R.string.diagnostics_share))
                        }
                        OutlinedButton(onClick = onRefresh) { Text(stringResource(R.string.diagnostics_refresh)) }
                    }
                }
                item {
                    Text(
                        stringResource(R.string.diagnostics_last_sync_header),
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Text(
                        snap.lastSync?.toDisplayText() ?: stringResource(R.string.diagnostics_last_sync_none),
                        fontFamily = FontFamily.Monospace,
                        fontSize = 12.sp,
                        modifier = Modifier.testTag("last_sync"),
                    )
                }
                item {
                    Text(
                        stringResource(R.string.diagnostics_unsynced_header),
                        style = MaterialTheme.typography.titleMedium,
                    )
                    if (snap.unsyncedEvents.isEmpty()) Text(stringResource(R.string.diagnostics_unsynced_none))
                }
                items(snap.unsyncedEvents, key = { it.id }) { e ->
                    Text(
                        stringResource(
                            R.string.diagnostics_unsynced_row,
                            Instant.ofEpochMilli(e.timestampUtc).toString(),
                            e.trackerId,
                            e.source + if (e.deleted) " (deleted)" else "",
                        ),
                        fontFamily = FontFamily.Monospace,
                        fontSize = 12.sp,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                item {
                    Text(
                        stringResource(R.string.diagnostics_log_header),
                        style = MaterialTheme.typography.titleMedium,
                    )
                    if (state.logTail.isEmpty()) Text(stringResource(R.string.diagnostics_log_empty))
                }
                items(state.logTail.size) { i ->
                    Text(state.logTail[i], fontFamily = FontFamily.Monospace, fontSize = 11.sp)
                }
            }
        }
    }
}
