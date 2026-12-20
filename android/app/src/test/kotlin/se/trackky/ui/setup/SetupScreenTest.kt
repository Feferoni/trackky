package se.trackky.ui.setup

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import se.trackky.ui.settings.SettingsActions
import se.trackky.ui.settings.SettingsScreen
import se.trackky.ui.settings.SettingsState
import se.trackky.ui.theme.TrackkyTheme

@RunWith(RobolectricTestRunner::class)
class SetupScreenTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun confirmScreen_showsHostPortAndFingerprint_andBothButtonsWork() {
        var confirmed = 0
        var cancelled = 0
        val state = SetupState(SetupStage.CONFIRM, host = "192.168.1.50", port = 8443, fingerprint = "AA:BB:CC")
        compose.setContent {
            TrackkyTheme { SetupScreen(state, SetupActions(onConfirm = { confirmed++ }, onCancel = { cancelled++ })) }
        }
        compose.onNodeWithTag("setup_host").assertIsDisplayed()
        compose.onNodeWithTag("setup_port").assertIsDisplayed()
        compose.onNodeWithTag("setup_fingerprint").assertIsDisplayed()
        compose.onNodeWithTag("setup_cancel").performClick()
        assertEquals(0, confirmed)
        assertEquals(1, cancelled)
        compose.onNodeWithTag("setup_confirm").performClick()
        assertEquals(1, confirmed)
    }

    @Test
    fun syncTab_hasAScanButton() {
        var scans = 0
        compose.setContent {
            TrackkyTheme {
                SettingsScreen(
                    SettingsState(),
                    "",
                    SettingsActions(onScanQr = { scans++ }),
                )
            }
        }
        compose.onNodeWithTag("scan_qr").performClick()
        assertEquals(1, scans)
    }

    @Test
    fun confirmScreen_showsTheRemoteHost_onlyWhenTheLinkHasOne() {
        compose.setContent {
            TrackkyTheme {
                SetupScreen(
                    SetupState(
                        SetupStage.CONFIRM,
                        host = "pi.lan",
                        port = 443,
                        fingerprint = "AA",
                        remoteHost = "100.64.1.2",
                    ),
                    SetupActions(),
                )
            }
        }
        compose.onNodeWithTag("setup_remote").assertIsDisplayed()
        compose.onNodeWithText("100.64.1.2").assertIsDisplayed()
    }

    @Test
    fun confirmScreen_hasNoRemoteLine_withoutARemoteHost() {
        compose.setContent {
            TrackkyTheme {
                SetupScreen(
                    SetupState(SetupStage.CONFIRM, host = "pi.lan", port = 443, fingerprint = "AA"),
                    SetupActions(),
                )
            }
        }
        compose.onNodeWithTag("setup_remote").assertDoesNotExist()
    }
}
