package se.trackky.ui.settings

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SecureTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import se.trackky.R
import se.trackky.display.TimeFormatter
import se.trackky.sync.AddressProblem
import se.trackky.sync.AndroidLocalNetworkAccess
import se.trackky.sync.ErrorKind
import se.trackky.sync.PinStatus
import se.trackky.sync.SyncInterval
import se.trackky.sync.SyncServices
import se.trackky.sync.Via

@Composable
fun SettingsRoute(
    sync: SyncServices,
    timeFormatter: TimeFormatter,
) {
    val vm: SettingsViewModel = viewModel(factory = SettingsViewModel.factory(sync, timeFormatter))
    val state by vm.state.collectAsStateWithLifecycle()
    val token by vm.tokenDraft.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val permissionLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission(), vm::onPermissionResult)
    LaunchedEffect(state.permissionRequest) {
        if (state.permissionRequest) {
            vm.onPermissionRequestLaunched()
            permissionLauncher.launch(AndroidLocalNetworkAccess.PERMISSION)
        }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { vm.onResume() }
    SettingsScreen(
        state = state,
        token = token,
        actions =
            SettingsActions(
                onHost = vm::onHost,
                onPort = vm::onPort,
                onRemoteHost = vm::onRemoteHost,
                onRemotePort = vm::onRemotePort,
                onScheme = vm::onScheme,
                onInterval = vm::onInterval,
                onAllowPlainHttp = vm::onAllowPlainHttp,
                onToken = vm::onToken,
                onClearToken = vm::clearToken,
                onEnabled = vm::onEnabled,
                onSave = vm::save,
                onTest = vm::testConnection,
                onSyncNow = vm::syncNow,
                onAcceptPin = vm::acceptPin,
                onDismissPin = vm::dismissPin,
                onRepin = vm::repin,
                onScanQr = { context.startActivity(Intent(context, se.trackky.ui.setup.ScanActivity::class.java)) },
                onOpenAppSettings = {
                    context.startActivity(
                        Intent(
                            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            Uri.fromParts("package", context.packageName, null),
                        ),
                    )
                },
            ),
    )
}

class SettingsActions(
    val onHost: (String) -> Unit = {},
    val onPort: (String) -> Unit = {},
    val onRemoteHost: (String) -> Unit = {},
    val onRemotePort: (String) -> Unit = {},
    val onScheme: (String) -> Unit = {},
    val onInterval: (SyncInterval) -> Unit = {},
    val onAllowPlainHttp: (Boolean) -> Unit = {},
    val onToken: (String) -> Unit = {},
    val onClearToken: () -> Unit = {},
    val onEnabled: (Boolean) -> Unit = {},
    val onSave: () -> Unit = {},
    val onTest: () -> Unit = {},
    val onSyncNow: () -> Unit = {},
    val onAcceptPin: () -> Unit = {},
    val onDismissPin: () -> Unit = {},
    val onRepin: () -> Unit = {},
    val onScanQr: () -> Unit = {},
    val onOpenAppSettings: () -> Unit = {},
)

/** Settings → Connection: the permission notice, then Connection info and Sync. */
@Composable
fun SettingsScreen(
    state: SettingsState,
    token: String,
    actions: SettingsActions,
) {
    SettingsPage(SettingsArea.CONNECTION) {
        if (state.permissionDenied) PermissionDenied(actions.onOpenAppSettings)
        SettingsSectionBlock(SettingsSection.CONNECTION_INFO) { ConnectionInfo(state, token, actions) }
        SettingsSectionBlock(SettingsSection.SYNC) { SyncSection(state, actions) }
    }
    state.pinPrompt?.let { PinDialog(it, actions) }
}

@Composable
private fun ConnectionInfo(
    state: SettingsState,
    token: String,
    actions: SettingsActions,
) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Button(onClick = actions.onScanQr, modifier = Modifier.fillMaxWidth().testTag("scan_qr")) {
            Text(stringResource(R.string.settings_scan_qr))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            FilterChip(
                selected = state.scheme == "https",
                onClick = { actions.onScheme("https") },
                label = { Text("https") },
                modifier = Modifier.testTag("scheme_https"),
            )
            FilterChip(
                selected = state.scheme == "http",
                onClick = { actions.onScheme("http") },
                enabled = state.allowPlainHttp,
                label = { Text("http") },
                modifier = Modifier.testTag("scheme_http"),
            )
        }
        OutlinedTextField(
            value = state.host,
            onValueChange = actions.onHost,
            label = { Text(stringResource(R.string.settings_host)) },
            placeholder = { Text("192.168.1.50") },
            singleLine = true,
            isError = state.addressProblem != null && state.addressProblem != AddressProblem.BAD_PORT,
            supportingText = {
                state.addressProblem?.takeIf { it != AddressProblem.BAD_PORT }?.let {
                    Text(
                        stringResource(problemText(it)),
                    )
                }
            },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
            modifier = Modifier.fillMaxWidth().testTag("host"),
        )
        OutlinedTextField(
            value = state.port,
            onValueChange = actions.onPort,
            label = { Text(stringResource(R.string.settings_port)) },
            placeholder = { Text(if (state.scheme == "http") "80" else "443") },
            singleLine = true,
            isError = state.addressProblem == AddressProblem.BAD_PORT,
            supportingText = {
                if (state.addressProblem == AddressProblem.BAD_PORT) {
                    Text(stringResource(problemText(AddressProblem.BAD_PORT)))
                } else {
                    Text(stringResource(R.string.settings_port_default))
                }
            },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            modifier = Modifier.fillMaxWidth().testTag("port"),
        )
        Text(stringResource(R.string.settings_remote_title), style = MaterialTheme.typography.titleSmall)
        OutlinedTextField(
            value = state.remoteHost,
            onValueChange = actions.onRemoteHost,
            label = { Text(stringResource(R.string.settings_remote_host)) },
            placeholder = { Text("100.64.0.1") },
            singleLine = true,
            isError = state.remoteProblem != null && state.remoteProblem != AddressProblem.BAD_PORT,
            supportingText = {
                val problem = state.remoteProblem?.takeIf { it != AddressProblem.BAD_PORT }
                if (problem != null) {
                    Text(stringResource(problemText(problem)))
                } else {
                    Text(stringResource(R.string.settings_remote_hint))
                }
            },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
            modifier = Modifier.fillMaxWidth().testTag("remote_host"),
        )
        OutlinedTextField(
            value = state.remotePort,
            onValueChange = actions.onRemotePort,
            label = { Text(stringResource(R.string.settings_remote_port)) },
            placeholder = { Text("443") },
            singleLine = true,
            isError = state.remoteProblem == AddressProblem.BAD_PORT,
            supportingText = {
                if (state.remoteProblem == AddressProblem.BAD_PORT) {
                    Text(stringResource(problemText(AddressProblem.BAD_PORT)))
                }
            },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            modifier = Modifier.fillMaxWidth().testTag("remote_port"),
        )
        SwitchRow(R.string.settings_allow_plain, state.allowPlainHttp, actions.onAllowPlainHttp, "allow_plain")
        // Masked by SecureTextField (no copy, no suggestions). The text lives only in this plain `remember` state
        // (never rememberSaveable, so it is not written to the saved instance state) and the VM draft.
        val tokenState = remember { TextFieldState(token) }
        // Reveal state is local too: it resets when the screen is left and when the app goes to the background.
        var tokenVisible by remember { mutableStateOf(false) }
        LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { tokenVisible = false }
        LaunchedEffect(tokenState) { snapshotFlow { tokenState.text.toString() }.collect(actions.onToken) }
        LaunchedEffect(token) { if (token.isEmpty() && tokenState.text.isNotEmpty()) tokenState.clearText() }
        SecureTextField(
            state = tokenState,
            label = { Text(stringResource(R.string.settings_token)) },
            supportingText = { if (state.tokenSet) Text(stringResource(R.string.settings_token_saved)) },
            textObfuscationMode =
                if (tokenVisible) TextObfuscationMode.Visible else TextObfuscationMode.RevealLastTyped,
            trailingIcon = {
                TextButton(onClick = { tokenVisible = !tokenVisible }, modifier = Modifier.testTag("token_toggle")) {
                    Text(
                        stringResource(
                            if (tokenVisible) R.string.settings_token_hide else R.string.settings_token_show,
                        ),
                    )
                }
            },
            modifier = Modifier.fillMaxWidth().testTag("token"),
        )
        if (state.tokenSet) {
            TextButton(onClick = actions.onClearToken, modifier = Modifier.testTag("clear_token")) {
                Text(stringResource(R.string.settings_token_clear))
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = actions.onSave, enabled = !state.busy, modifier = Modifier.testTag("save")) {
                Text(stringResource(R.string.settings_save))
            }
            OutlinedButton(onClick = actions.onTest, enabled = !state.busy, modifier = Modifier.testTag("test")) {
                Text(stringResource(R.string.settings_test))
            }
        }
        state.notice?.takeIf { !it.isSyncNotice }?.let { NoticeText(it, actions.onRepin) }
        state.pinnedFingerprint?.let {
            Text(stringResource(R.string.settings_pinned), style = MaterialTheme.typography.titleMedium)
            Text(it, fontFamily = FontFamily.Monospace, fontSize = 12.sp, modifier = Modifier.testTag("pinned"))
        }
        when (state.pinStatus) {
            PinStatus.OUTDATED -> {
                Column(modifier = Modifier.testTag("pin_outdated"), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        stringResource(R.string.settings_pin_outdated),
                        color = MaterialTheme.colorScheme.error,
                    )
                    OutlinedButton(
                        onClick = actions.onRepin,
                        enabled = !state.busy,
                        modifier = Modifier.testTag("repin_outdated"),
                    ) { Text(stringResource(R.string.settings_repin)) }
                }
            }

            PinStatus.FALLBACK -> {
                Text(stringResource(R.string.settings_pin_fallback), modifier = Modifier.testTag("pin_fallback"))
            }

            PinStatus.ROOT, PinStatus.NONE -> {
                // Nothing to say: a root pin survives renewals.
            }
        }
    }
}

@Composable
private fun SyncSection(
    state: SettingsState,
    actions: SettingsActions,
) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        SwitchRow(R.string.settings_sync_on, state.enabled, actions.onEnabled, "sync_on")
        Text(stringResource(R.string.settings_interval), style = MaterialTheme.typography.titleSmall)
        SyncInterval.entries.forEach { option ->
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .selectable(
                            selected = state.interval == option,
                            role = Role.RadioButton,
                        ) { actions.onInterval(option) }
                        .testTag("interval_${option.key}"),
            ) {
                RadioButton(selected = state.interval == option, onClick = null)
                Text(stringResource(intervalText(option)), modifier = Modifier.padding(start = 8.dp))
            }
        }
        OutlinedButton(
            onClick = actions.onSyncNow,
            enabled = !state.busy && state.enabled,
            modifier = Modifier.testTag("sync_now"),
        ) { Text(stringResource(R.string.settings_sync_now)) }
        state.notice?.takeIf { it.isSyncNotice }?.let { NoticeText(it, actions.onRepin) }
        Text(stringResource(R.string.settings_status), style = MaterialTheme.typography.titleMedium)
        Text(
            stringResource(
                R.string.settings_last_success,
                state.lastSuccess ?: stringResource(R.string.settings_never),
            ),
            modifier = Modifier.testTag("last_success"),
        )
        state.lastVia?.let {
            Text(
                stringResource(if (it == Via.REMOTE) R.string.settings_via_remote else R.string.settings_via_home),
                modifier = Modifier.testTag("last_via"),
            )
        }
        val error = state.lastError
        if (error == null) {
            Text(stringResource(R.string.settings_no_error), modifier = Modifier.testTag("last_error"))
        } else {
            Column(modifier = Modifier.testTag("last_error")) {
                Text(stringResource(R.string.settings_last_error, error.at, error.errorClass))
                error.message?.let { Text(it, fontSize = 12.sp) }
                Text(
                    stringResource(R.string.settings_request_id, error.requestId ?: "-"),
                    fontFamily = FontFamily.Monospace,
                    fontSize = 12.sp,
                )
            }
        }
        if (state.blocked) Text(stringResource(R.string.settings_blocked), color = MaterialTheme.colorScheme.error)
    }
}

@Composable
private fun PermissionDenied(onOpenAppSettings: () -> Unit) {
    Column(modifier = Modifier.testTag("permission_denied"), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            stringResource(R.string.settings_permission_title),
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.error,
        )
        Text(stringResource(R.string.settings_permission_explain))
        OutlinedButton(onClick = onOpenAppSettings, modifier = Modifier.testTag("open_app_settings")) {
            Text(stringResource(R.string.settings_permission_open_settings))
        }
    }
}

@Composable
private fun SwitchRow(
    label: Int,
    checked: Boolean,
    onChange: (Boolean) -> Unit,
    tag: String,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Text(stringResource(label), modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onChange, modifier = Modifier.testTag(tag))
    }
}

@Composable
private fun NoticeText(
    notice: Notice,
    onRepin: () -> Unit,
) {
    Column(modifier = Modifier.testTag("notice")) {
        when (notice) {
            Notice.Saved -> {
                Text(stringResource(R.string.settings_saved))
            }

            is Notice.RemoteInvalid -> {
                Text(
                    stringResource(R.string.settings_remote_invalid, stringResource(problemText(notice.problem))),
                    color = MaterialTheme.colorScheme.error,
                )
            }

            is Notice.AddressInvalid -> {
                Text(stringResource(problemText(notice.problem)), color = MaterialTheme.colorScheme.error)
            }

            is Notice.ConnectionOk -> {
                Text(stringResource(R.string.settings_connection_ok, notice.version))
            }

            is Notice.ConnectionFailed -> {
                Text(
                    stringResource(R.string.settings_connection_failed, kindText(notice.kind), notice.message),
                    color = MaterialTheme.colorScheme.error,
                )
                notice.requestId?.let { Text(stringResource(R.string.settings_request_id, it), fontSize = 12.sp) }
                if (notice.canRepin) {
                    OutlinedButton(onClick = onRepin, modifier = Modifier.testTag("repin")) {
                        Text(stringResource(R.string.settings_repin))
                    }
                }
            }

            Notice.SyncOk -> {
                Text(stringResource(R.string.settings_sync_ok))
            }

            is Notice.SyncFailed -> {
                Text(
                    stringResource(R.string.settings_sync_failed, kindText(notice.kind), notice.message),
                    color = MaterialTheme.colorScheme.error,
                )
            }

            Notice.SyncOff -> {
                Text(stringResource(R.string.settings_sync_is_off))
            }
        }
    }
}

@Composable
private fun PinDialog(
    prompt: PinPrompt,
    actions: SettingsActions,
) {
    AlertDialog(
        onDismissRequest = actions.onDismissPin,
        title = {
            Text(
                stringResource(
                    if (prompt.previousFingerprint ==
                        null
                    ) {
                        R.string.pin_title
                    } else {
                        R.string.pin_title_changed
                    },
                ),
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.pin_explain))
                Text(
                    prompt.fingerprint,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 13.sp,
                    modifier = Modifier.testTag("pin_fingerprint"),
                )
                Text(
                    stringResource(R.string.pin_expires, prompt.expires),
                    modifier = Modifier.testTag("pin_expires"),
                )
                if (!prompt.isRoot) Text(stringResource(R.string.pin_not_root), color = MaterialTheme.colorScheme.error)
                prompt.previousFingerprint?.let {
                    Text(stringResource(R.string.pin_previous), style = MaterialTheme.typography.titleSmall)
                    Text(it, fontFamily = FontFamily.Monospace, fontSize = 12.sp)
                }
            }
        },
        confirmButton = {
            TextButton(onClick = actions.onAcceptPin, modifier = Modifier.testTag("pin_accept")) {
                Text(stringResource(R.string.pin_accept))
            }
        },
        dismissButton = { TextButton(onClick = actions.onDismissPin) { Text(stringResource(R.string.pin_cancel)) } },
    )
}

/** Notices from the sync switch's buttons show in the Sync section; the others in Connection info. */
private val Notice.isSyncNotice: Boolean
    get() = this is Notice.SyncOk || this is Notice.SyncFailed || this is Notice.SyncOff

private fun problemText(problem: AddressProblem): Int =
    when (problem) {
        AddressProblem.EMPTY -> R.string.settings_problem_empty
        AddressProblem.NOT_A_URL -> R.string.settings_problem_not_url
        AddressProblem.BAD_SCHEME -> R.string.settings_problem_scheme
        AddressProblem.EXTRA_PARTS -> R.string.settings_problem_extra
        AddressProblem.BAD_PORT -> R.string.settings_problem_port
        AddressProblem.PLAIN_HTTP_OFF -> R.string.settings_problem_http_off
        AddressProblem.PLAIN_HTTP_NOT_PRIVATE -> R.string.settings_problem_http_public
        AddressProblem.REMOTE_NOT_HTTPS -> R.string.settings_problem_remote_https
    }

private fun kindText(kind: ErrorKind): String = kind.wireName

private fun intervalText(interval: SyncInterval): Int =
    when (interval) {
        SyncInterval.MIN_15 -> R.string.settings_interval_15m
        SyncInterval.MIN_30 -> R.string.settings_interval_30m
        SyncInterval.HOUR_1 -> R.string.settings_interval_1h
        SyncInterval.HOUR_6 -> R.string.settings_interval_6h
        SyncInterval.MANUAL -> R.string.settings_interval_manual
    }
