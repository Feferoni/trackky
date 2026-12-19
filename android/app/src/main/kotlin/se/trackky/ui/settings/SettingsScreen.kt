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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SecureTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import se.trackky.R
import se.trackky.sync.AddressProblem
import se.trackky.sync.AndroidLocalNetworkAccess
import se.trackky.sync.ErrorKind
import se.trackky.sync.SyncServices

@Composable
fun SettingsRoute(
    sync: SyncServices,
    onBack: () -> Unit,
) {
    val vm: SettingsViewModel = viewModel(factory = SettingsViewModel.factory(sync))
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
                onBack = onBack,
                onAddress = vm::onAddress,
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
    val onBack: () -> Unit = {},
    val onAddress: (String) -> Unit = {},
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
    val onOpenAppSettings: () -> Unit = {},
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    state: SettingsState,
    token: String,
    actions: SettingsActions,
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.settings_title)) },
                navigationIcon = {
                    IconButton(onClick = actions.onBack) {
                        Icon(painterResource(R.drawable.ic_ui_arrow_back), stringResource(R.string.trackers_back))
                    }
                },
            )
        },
    ) { padding ->
        Column(
            modifier =
                Modifier
                    .padding(padding)
                    .padding(horizontal = 16.dp)
                    .verticalScroll(rememberScrollState())
                    .testTag("settings_list"),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            OutlinedTextField(
                value = state.address,
                onValueChange = actions.onAddress,
                label = { Text(stringResource(R.string.settings_address)) },
                placeholder = { Text("https://192.168.1.50") },
                singleLine = true,
                isError = state.addressProblem != null,
                supportingText = { state.addressProblem?.let { Text(stringResource(problemText(it))) } },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                modifier = Modifier.fillMaxWidth().testTag("address"),
            )
            SwitchRow(R.string.settings_allow_plain, state.allowPlainHttp, actions.onAllowPlainHttp, "allow_plain")
            // Masked by SecureTextField (no copy, no suggestions); the text lives only in this state and the VM draft.
            val tokenState = rememberTextFieldState()
            LaunchedEffect(tokenState) { snapshotFlow { tokenState.text.toString() }.collect(actions.onToken) }
            LaunchedEffect(token) { if (token.isEmpty() && tokenState.text.isNotEmpty()) tokenState.clearText() }
            SecureTextField(
                state = tokenState,
                label = { Text(stringResource(R.string.settings_token)) },
                supportingText = { if (state.tokenSet) Text(stringResource(R.string.settings_token_saved)) },
                modifier = Modifier.fillMaxWidth().testTag("token"),
            )
            if (state.tokenSet) {
                TextButton(onClick = actions.onClearToken, modifier = Modifier.testTag("clear_token")) {
                    Text(stringResource(R.string.settings_token_clear))
                }
            }
            SwitchRow(R.string.settings_sync_on, state.enabled, actions.onEnabled, "sync_on")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = actions.onSave, enabled = !state.busy, modifier = Modifier.testTag("save")) {
                    Text(stringResource(R.string.settings_save))
                }
                OutlinedButton(onClick = actions.onTest, enabled = !state.busy, modifier = Modifier.testTag("test")) {
                    Text(stringResource(R.string.settings_test))
                }
                OutlinedButton(
                    onClick = actions.onSyncNow,
                    enabled = !state.busy && state.enabled,
                    modifier = Modifier.testTag("sync_now"),
                ) { Text(stringResource(R.string.settings_sync_now)) }
            }
            if (state.permissionDenied) PermissionDenied(actions.onOpenAppSettings)
            state.notice?.let { NoticeText(it, actions.onRepin) }
            Text(stringResource(R.string.settings_status), style = MaterialTheme.typography.titleMedium)
            Text(
                stringResource(
                    R.string.settings_last_success,
                    state.lastSuccess ?: stringResource(R.string.settings_never),
                ),
                modifier = Modifier.testTag("last_success"),
            )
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
            state.pinnedFingerprint?.let {
                Text(stringResource(R.string.settings_pinned), style = MaterialTheme.typography.titleMedium)
                Text(it, fontFamily = FontFamily.Monospace, fontSize = 12.sp, modifier = Modifier.testTag("pinned"))
            }
        }
    }
    state.pinPrompt?.let { PinDialog(it, actions) }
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

private fun problemText(problem: AddressProblem): Int =
    when (problem) {
        AddressProblem.EMPTY -> R.string.settings_problem_empty
        AddressProblem.NOT_A_URL -> R.string.settings_problem_not_url
        AddressProblem.BAD_SCHEME -> R.string.settings_problem_scheme
        AddressProblem.EXTRA_PARTS -> R.string.settings_problem_extra
        AddressProblem.PLAIN_HTTP_OFF -> R.string.settings_problem_http_off
        AddressProblem.PLAIN_HTTP_NOT_PRIVATE -> R.string.settings_problem_http_public
    }

private fun kindText(kind: ErrorKind): String = kind.wireName
