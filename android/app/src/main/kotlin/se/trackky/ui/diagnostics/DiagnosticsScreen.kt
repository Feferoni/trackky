package se.trackky.ui.diagnostics

import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import se.trackky.R
import se.trackky.diagnostics.DiagnosticsSource
import se.trackky.diagnostics.ShareLogs
import se.trackky.ui.settings.SettingsArea
import se.trackky.ui.settings.SettingsPage
import se.trackky.ui.settings.SettingsSection
import se.trackky.ui.settings.SettingsSectionBlock
import java.time.Instant

@Composable
fun DiagnosticsRoute(source: DiagnosticsSource) {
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
    DiagnosticsScreen(state, vm::refresh, vm::share)
}

/** Settings → Info: App info (the app, the counts, the entries not yet synced) and Logs. */
@Composable
fun DiagnosticsScreen(
    state: DiagnosticsState,
    onRefresh: () -> Unit,
    onShare: () -> Unit,
) {
    val snap = state.snapshot
    SettingsPage(SettingsArea.INFO) {
        SettingsSectionBlock(SettingsSection.APP_INFO) {
            if (snap != null) {
                Column(modifier = Modifier.testTag("app_info"), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(stringResource(R.string.diagnostics_version, snap.app.appVersion, snap.app.buildType))
                    Text(stringResource(R.string.diagnostics_android, snap.app.androidVersion))
                    Text(stringResource(R.string.diagnostics_device, snap.app.deviceModel))
                    Text(stringResource(R.string.diagnostics_device_id, snap.deviceId))
                    Text(
                        stringResource(R.string.diagnostics_currency, snap.currency),
                        Modifier.testTag("diag_currency"),
                    )
                    Text(
                        stringResource(
                            R.string.diagnostics_counts,
                            snap.counts.trackers,
                            snap.counts.events,
                            snap.counts.unsynced,
                        ),
                    )
                    Text(
                        stringResource(R.string.diagnostics_unsynced_header),
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.padding(top = 6.dp),
                    )
                    if (snap.unsyncedEvents.isEmpty()) Text(stringResource(R.string.diagnostics_unsynced_none))
                    snap.unsyncedEvents.take(MAX_UNSYNCED_SHOWN).forEach { e ->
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
                    val hidden = snap.unsyncedEvents.size - MAX_UNSYNCED_SHOWN
                    if (hidden > 0) Text(pluralStringResource(R.plurals.diagnostics_unsynced_more, hidden, hidden))
                }
            }
        }
        SettingsSectionBlock(SettingsSection.LOGS) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = onShare, enabled = !state.sharing, modifier = Modifier.testTag("share_logs")) {
                    Text(stringResource(R.string.diagnostics_share))
                }
                OutlinedButton(onClick = onRefresh, modifier = Modifier.testTag("refresh_logs")) {
                    Text(stringResource(R.string.diagnostics_refresh))
                }
            }
            if (snap != null) {
                Column(modifier = Modifier.testTag("log_tail")) {
                    if (state.logTail.isEmpty()) Text(stringResource(R.string.diagnostics_log_empty))
                    state.logTail.forEach { line -> Text(line, fontFamily = FontFamily.Monospace, fontSize = 11.sp) }
                }
            }
        }
    }
}

/** The list is not lazy (the page scrolls as a whole), so a long backlog is cut; the count line has the total. */
private const val MAX_UNSYNCED_SHOWN = 100
