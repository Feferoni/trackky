package se.trackky.ui.setup

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import se.trackky.R
import se.trackky.sync.AddressProblem
import se.trackky.sync.SetupLinkProblem

class SetupActions(
    val onConfirm: () -> Unit = {},
    val onCancel: () -> Unit = {},
    val onRetry: () -> Unit = {},
    val onDone: () -> Unit = {},
)

/**
 * The screens after a link was read: confirm, applying, result, or why the link was refused. Shown for the
 * stages other than WAITING (the scanner owns that one). Shows the host, port and CA fingerprint, never the token.
 */
@Composable
fun SetupScreen(
    state: SetupState,
    actions: SetupActions,
    insets: WindowInsets = WindowInsets.safeDrawing,
) {
    Column(
        modifier =
            Modifier
                .fillMaxSize()
                .windowInsetsPadding(insets)
                .padding(16.dp)
                .verticalScroll(rememberScrollState())
                .testTag("setup_screen"),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(stringResource(R.string.setup_title), style = MaterialTheme.typography.headlineSmall)
        when (state.stage) {
            SetupStage.CONFIRM -> Confirm(state, actions)
            SetupStage.APPLYING -> Applying()
            SetupStage.DONE -> Done(state.outcome, actions)
            SetupStage.REJECTED -> Rejected(state.rejected, actions)
            SetupStage.WAITING, SetupStage.CANCELLED -> Unit
        }
    }
}

@Composable
private fun Confirm(
    state: SetupState,
    actions: SetupActions,
) {
    Text(stringResource(R.string.setup_explain))
    Text(stringResource(R.string.setup_server), style = MaterialTheme.typography.titleSmall)
    Text(state.host, fontFamily = FontFamily.Monospace, modifier = Modifier.testTag("setup_host"))
    Text(stringResource(R.string.setup_port, state.port), modifier = Modifier.testTag("setup_port"))
    state.remoteHost?.let {
        Text(stringResource(R.string.setup_remote), style = MaterialTheme.typography.titleSmall)
        Text(it, fontFamily = FontFamily.Monospace, modifier = Modifier.testTag("setup_remote"))
    }
    val fingerprint = state.fingerprint
    if (fingerprint != null) {
        Text(stringResource(R.string.setup_fingerprint), style = MaterialTheme.typography.titleSmall)
        Text(
            fingerprint,
            fontFamily = FontFamily.Monospace,
            fontSize = 13.sp,
            modifier = Modifier.testTag("setup_fingerprint"),
        )
        Text(stringResource(R.string.setup_compare))
    } else {
        Text(stringResource(R.string.setup_plain_http), color = MaterialTheme.colorScheme.error)
    }
    Text(stringResource(R.string.setup_token_note))
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(onClick = actions.onConfirm, modifier = Modifier.testTag("setup_confirm")) {
            Text(stringResource(R.string.setup_confirm))
        }
        OutlinedButton(onClick = actions.onCancel, modifier = Modifier.testTag("setup_cancel")) {
            Text(stringResource(R.string.setup_cancel))
        }
    }
}

@Composable
private fun Applying() {
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.testTag("setup_applying")) {
        CircularProgressIndicator()
        Text(stringResource(R.string.setup_applying))
    }
}

@Composable
private fun Done(
    outcome: SetupOutcome?,
    actions: SetupActions,
) {
    val ok = outcome == SetupOutcome.SyncOk
    Column(modifier = Modifier.testTag("setup_result"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            outcomeText(outcome),
            color = if (ok) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.error,
        )
        if (outcome is SetupOutcome.CaMismatch) {
            Text(
                stringResource(R.string.setup_expected, outcome.expected),
                fontFamily = FontFamily.Monospace,
                fontSize = 12.sp,
            )
            Text(
                stringResource(R.string.setup_actual, outcome.actual),
                fontFamily = FontFamily.Monospace,
                fontSize = 12.sp,
            )
        }
        if (outcome == SetupOutcome.PermissionDenied) Text(stringResource(R.string.settings_permission_explain))
    }
    Button(onClick = actions.onDone, modifier = Modifier.testTag("setup_done")) {
        Text(stringResource(R.string.setup_done))
    }
}

@Composable
private fun Rejected(
    problem: SetupLinkProblem?,
    actions: SetupActions,
) {
    Text(
        stringResource(R.string.setup_rejected, stringResource(problemText(problem))),
        color = MaterialTheme.colorScheme.error,
        modifier = Modifier.testTag("setup_rejected"),
    )
    Button(onClick = actions.onRetry, modifier = Modifier.testTag("setup_retry")) {
        Text(stringResource(R.string.setup_retry))
    }
    OutlinedButton(onClick = actions.onCancel) { Text(stringResource(R.string.setup_cancel)) }
}

@Composable
private fun outcomeText(outcome: SetupOutcome?): String =
    when (outcome) {
        SetupOutcome.SyncOk -> {
            stringResource(R.string.setup_ok)
        }

        is SetupOutcome.SyncFailed -> {
            stringResource(R.string.setup_sync_failed, outcome.kind.wireName, outcome.message)
        }

        SetupOutcome.SyncOff -> {
            stringResource(R.string.setup_sync_off)
        }

        is SetupOutcome.Invalid -> {
            stringResource(
                R.string.setup_invalid,
                stringResource(addressProblemText(outcome.problem)),
            )
        }

        is SetupOutcome.CaMismatch -> {
            stringResource(R.string.setup_ca_mismatch)
        }

        is SetupOutcome.Failed -> {
            stringResource(R.string.setup_failed, outcome.kind.wireName, outcome.message)
        }

        SetupOutcome.PermissionDenied -> {
            stringResource(R.string.setup_permission_denied)
        }

        null -> {
            ""
        }
    }

private fun addressProblemText(problem: AddressProblem): Int =
    when (problem) {
        AddressProblem.PLAIN_HTTP_OFF -> R.string.settings_problem_http_off
        AddressProblem.PLAIN_HTTP_NOT_PRIVATE -> R.string.settings_problem_http_public
        AddressProblem.REMOTE_NOT_HTTPS -> R.string.settings_problem_remote_https
        else -> R.string.settings_problem_not_url
    }

private fun problemText(problem: SetupLinkProblem?): Int =
    when (problem) {
        SetupLinkProblem.UNKNOWN_VERSION -> R.string.setup_problem_version

        SetupLinkProblem.NOT_HTTPS,
        SetupLinkProblem.HTTP_NOT_PRIVATE,
        SetupLinkProblem.HTTP_WITH_CA,
        -> R.string.setup_problem_https

        SetupLinkProblem.NOT_A_SETUP_LINK, null -> R.string.setup_problem_not_setup

        else -> R.string.setup_problem_malformed
    }
