package se.trackky.ui.setup

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import se.trackky.MainActivity
import se.trackky.R
import se.trackky.TrackkyApp
import se.trackky.sync.AndroidLocalNetworkAccess
import se.trackky.ui.settings.SettingsSection
import se.trackky.ui.theme.TrackkyTheme

/**
 * Exported for the `trackky://setup` link only (sent by `mise run android:setup` or another app). It reads the
 * link once, clears it from the intent, and shows the confirm screen: nothing is applied before the user taps Confirm.
 */
class SetupLinkActivity : ComponentActivity() {
    private val vm: SetupViewModel by viewModels {
        SetupViewModel.factory((application as TrackkyApp).container.sync)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        // A recreated activity keeps the view model's state; the link is only read from a fresh start.
        if (savedInstanceState == null) takeLink(intent)
        setContent {
            TrackkyTheme { SetupHost(vm, onFinished = ::finishSetup) }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        takeLink(intent)
    }

    private fun takeLink(received: Intent?) {
        val raw = if (received?.action == Intent.ACTION_VIEW) received.dataString else null
        // The raw link (it holds the token) is not kept: neither in the intent nor in saved state.
        received?.data = null
        setIntent(Intent())
        vm.onLink(raw)
    }

    private fun finishSetup(openSync: Boolean) {
        if (openSync) {
            startActivity(
                Intent(this, MainActivity::class.java)
                    .putExtra(MainActivity.EXTRA_ROUTE, SettingsSection.CONNECTION_INFO.key),
            )
        }
        finish()
    }
}

/** Opened from the Sync tab: asks for the camera, scans, then shows the same confirm screen as the deep link. */
class ScanActivity : ComponentActivity() {
    private val vm: SetupViewModel by viewModels {
        SetupViewModel.factory((application as TrackkyApp).container.sync)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setContent {
            TrackkyTheme { SetupHost(vm, scanner = { ScannerWithPermission(vm) }, onFinished = { finish() }) }
        }
    }
}

@Composable
private fun SetupHost(
    vm: SetupViewModel,
    scanner: @Composable () -> Unit = {},
    onFinished: (openSync: Boolean) -> Unit,
) {
    val state by vm.state.collectAsStateWithLifecycle()
    val permissionLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission(), vm::onPermissionResult)
    LaunchedEffect(state.permissionRequest) {
        if (state.permissionRequest) {
            vm.onPermissionRequestLaunched()
            permissionLauncher.launch(AndroidLocalNetworkAccess.PERMISSION)
        }
    }
    LaunchedEffect(state.stage) { if (state.stage == SetupStage.CANCELLED) onFinished(false) }
    Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        when (state.stage) {
            SetupStage.WAITING -> {
                scanner()
            }

            SetupStage.CANCELLED -> {
                // the activity is finishing
            }

            else -> {
                SetupScreen(
                    state,
                    SetupActions(
                        onConfirm = vm::confirm,
                        onCancel = vm::cancel,
                        onRetry = vm::retry,
                        onDone = { onFinished(true) },
                    ),
                )
            }
        }
    }
}

/** The camera permission is asked here, after the user tapped "Scan QR code" in the Sync tab. */
@Composable
private fun ScannerWithPermission(vm: SetupViewModel) {
    val context = androidx.compose.ui.platform.LocalContext.current
    var granted by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED,
        )
    }
    var asked by remember { mutableStateOf(false) }
    val launcher =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
            granted = it
            asked = true
        }
    LaunchedEffect(Unit) { if (!granted) launcher.launch(Manifest.permission.CAMERA) }
    if (granted) {
        ScannerLayout(preview = { QrScannerView(onCode = vm::onLink) })
    } else if (asked) {
        CameraDenied(onTryAgain = { launcher.launch(Manifest.permission.CAMERA) }, onCancel = vm::cancel)
    }
}

/**
 * The preview fills the whole screen behind the bars; the hint sits below [insets] (cutout, status bar) plus 16 dp,
 * on a scrim so it stays readable over any camera image.
 */
@Composable
internal fun ScannerLayout(
    preview: @Composable () -> Unit,
    insets: WindowInsets = WindowInsets.safeDrawing,
) {
    Box(modifier = Modifier.fillMaxSize().testTag("scanner")) {
        Box(modifier = Modifier.fillMaxSize().testTag("scanner_preview")) { preview() }
        Text(
            stringResource(R.string.scan_hint),
            color = Color.White,
            modifier =
                Modifier
                    .align(Alignment.TopCenter)
                    .windowInsetsPadding(insets.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
                    .padding(16.dp)
                    .testTag("scan_hint")
                    .background(Color.Black.copy(alpha = SCRIM_ALPHA), RoundedCornerShape(8.dp))
                    .padding(horizontal = 12.dp, vertical = 8.dp),
        )
    }
}

private const val SCRIM_ALPHA = 0.6f

@Composable
internal fun CameraDenied(
    onTryAgain: () -> Unit,
    onCancel: () -> Unit,
    insets: WindowInsets = WindowInsets.safeDrawing,
) {
    Column(
        modifier =
            Modifier
                .fillMaxSize()
                .windowInsetsPadding(insets)
                .padding(16.dp)
                .verticalScroll(rememberScrollState())
                .testTag("camera_denied"),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(stringResource(R.string.scan_denied_title), style = MaterialTheme.typography.titleMedium)
        Text(stringResource(R.string.scan_denied_explain))
        Button(onClick = onTryAgain) { Text(stringResource(R.string.scan_try_again)) }
        OutlinedButton(onClick = onCancel) { Text(stringResource(R.string.setup_cancel)) }
    }
}
