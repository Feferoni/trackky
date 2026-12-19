package se.trackky.ui.settings

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import okhttp3.tls.HeldCertificate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import se.trackky.sync.ErrorKind
import se.trackky.sync.Fingerprint
import se.trackky.sync.PinCandidate
import se.trackky.ui.nav.Routes
import se.trackky.ui.nav.overflowEntries
import se.trackky.ui.theme.TrackkyTheme

@RunWith(RobolectricTestRunner::class)
class SettingsUiTest {
    @get:Rule val compose = createComposeRule()

    private fun show(
        state: SettingsState = SettingsState(),
        token: String = "",
        actions: SettingsActions = SettingsActions(),
    ) = compose.setContent { TrackkyTheme { SettingsScreen(state, token, actions) } }

    @Test
    fun permissionDenied_showsTheRationale_andAButtonToTheSystemSettings() {
        var opened = 0
        show(SettingsState(permissionDenied = true), actions = SettingsActions(onOpenAppSettings = { opened++ }))
        compose.onNodeWithText("Local network access is needed").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("open_app_settings").performScrollTo().performClick()
        assertEquals(1, opened)
    }

    @Test
    fun permissionGranted_hidesTheRationale() {
        show(SettingsState())
        compose.onNodeWithTag("permission_denied").assertDoesNotExist()
    }

    @Test
    fun settingsIsReachableFromTheOverflowMenu() {
        assertTrue(overflowEntries.any { it.route == Routes.SETTINGS })
    }

    @Test
    fun tokenField_isAPasswordField_thatReportsTypedText_andShowsOnlyAHintWhenSaved() {
        var typed = ""
        show(SettingsState(tokenSet = true), actions = SettingsActions(onToken = { typed = it }))
        compose.onNodeWithTag("token").assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Password))
        compose.onNodeWithText("Saved (hidden). Type to replace.").assertExists()
        compose.onNodeWithTag("token").performTextInput("my-secret")
        compose.waitForIdle()
        assertEquals("my-secret", typed)
        compose.onNodeWithTag("clear_token").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun lastSuccessAndLastErrorWithRequestId_areShown() {
        show(
            SettingsState(
                lastSuccess = "2026-12-19 12:00:00",
                lastError =
                    LastError(
                        "auth:unauthorized",
                        "unauthorized: missing or invalid API token",
                        "req-123",
                        "2026-12-19 12:05:00",
                    ),
                blocked = true,
            ),
        )
        compose
            .onNodeWithTag(
                "last_success",
            ).performScrollTo()
            .assert(hasText("Last successful sync: 2026-12-19 12:00:00"))
        compose.onNodeWithText("Request ID: req-123").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Sync is paused until you change the settings.").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun syncNow_isDisabledWhileSyncIsOff() {
        show(SettingsState(enabled = false))
        compose.onNodeWithTag("sync_now").assertIsNotEnabled()
    }

    @Test
    fun buttons_reportClicks_andAreDisabledWhileBusy() {
        var saved = 0
        var tested = 0
        var synced = 0
        show(
            SettingsState(enabled = true),
            actions = SettingsActions(onSave = { saved++ }, onTest = { tested++ }, onSyncNow = { synced++ }),
        )
        compose.onNodeWithTag("save").performClick()
        compose.onNodeWithTag("test").performClick()
        compose.onNodeWithTag("sync_now").assertIsEnabled().performClick()
        assertEquals(listOf(1, 1, 1), listOf(saved, tested, synced))
    }

    @Test
    fun busy_disablesTheButtons() {
        show(SettingsState(enabled = true, busy = true))
        compose.onNodeWithTag("test").assertIsNotEnabled()
        compose.onNodeWithTag("save").assertIsNotEnabled()
    }

    private fun prompt(isRoot: Boolean): PinPrompt {
        val cert =
            HeldCertificate
                .Builder()
                .commonName("x")
                .build()
                .certificate
        return PinPrompt(PinCandidate(cert, Fingerprint.of(cert), isRoot), null)
    }

    @Test
    fun pinDialog_showsTheFingerprint_andAcceptCallsBack() {
        var accepted = 0
        val p = prompt(isRoot = true)
        show(SettingsState(pinPrompt = p), actions = SettingsActions(onAcceptPin = { accepted++ }))
        compose.onNodeWithTag("pin_fingerprint").assertIsDisplayed().assert(hasText(p.fingerprint))
        compose.onNodeWithTag("pin_accept").performClick()
        assertEquals(1, accepted)
    }

    @Test
    fun pinDialog_warnsWhenTheServerDidNotSendItsRoot() {
        show(SettingsState(pinPrompt = prompt(isRoot = false)))
        compose.onNodeWithText("The server did not send its root CA", substring = true).assertIsDisplayed()
    }

    @Test
    fun tlsFailure_offersRepin() {
        var repinned = 0
        show(
            SettingsState(
                notice = Notice.ConnectionFailed(ErrorKind.TLS, "TLS: bad certificate", "r1", canRepin = true),
            ),
            actions = SettingsActions(onRepin = { repinned++ }),
        )
        compose.onNodeWithTag("repin").performScrollTo().performClick()
        assertEquals(1, repinned)
    }
}
