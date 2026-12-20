package se.trackky.ui.settings

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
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
import se.trackky.sync.AddressProblem
import se.trackky.sync.ErrorKind
import se.trackky.sync.Fingerprint
import se.trackky.sync.PinCandidate
import se.trackky.sync.PinStatus
import se.trackky.sync.SyncInterval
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
        compose.onNodeWithTag("save").performScrollTo().performClick()
        compose.onNodeWithTag("test").performScrollTo().performClick()
        compose
            .onNodeWithTag("sync_now")
            .performScrollTo()
            .assertIsEnabled()
            .performClick()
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
    fun pinDialog_warnsWhenTheServerDoesNotOfferItsRoot() {
        show(SettingsState(pinPrompt = prompt(isRoot = false)))
        compose.onNodeWithText("This server does not offer its root CA", substring = true).assertIsDisplayed()
    }

    @Test
    fun pinDialog_showsTheExpiry() {
        show(SettingsState(pinPrompt = prompt(isRoot = true)))
        compose.onNodeWithTag("pin_expires").assertIsDisplayed()
    }

    @Test
    fun outdatedPin_isExplained_andRepinIsOffered() {
        var repinned = 0
        show(
            SettingsState(pinnedFingerprint = "AA:BB", pinStatus = PinStatus.OUTDATED),
            actions = SettingsActions(onRepin = { repinned++ }),
        )
        compose.onNodeWithTag("pin_outdated").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("repin_outdated").performScrollTo().performClick()
        assertEquals(1, repinned)
    }

    @Test
    fun rootPin_showsNoWarning() {
        show(SettingsState(pinnedFingerprint = "AA:BB", pinStatus = PinStatus.ROOT))
        compose.onAllNodesWithTag("pin_outdated").assertCountEquals(0)
        compose.onAllNodesWithTag("pin_fallback").assertCountEquals(0)
    }

    @Test
    fun fallbackPin_saysItMayRotate() {
        show(SettingsState(pinnedFingerprint = "AA:BB", pinStatus = PinStatus.FALLBACK))
        compose.onNodeWithTag("pin_fallback").performScrollTo().assertIsDisplayed()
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

    @Test
    fun hostAndPortFields_reportTypedText_andShowTheDefaultPortHint() {
        var host by mutableStateOf("")
        var port by mutableStateOf("")
        compose.setContent {
            TrackkyTheme {
                SettingsScreen(
                    SettingsState(host = host, port = port),
                    "",
                    SettingsActions(onHost = { host = it }, onPort = { port = it }),
                )
            }
        }
        compose.onNodeWithTag("host").performScrollTo().performTextInput("192.168.1.50")
        compose.onNodeWithTag("port").performScrollTo().performTextInput("8443")
        compose.waitForIdle()
        assertEquals("192.168.1.50", host)
        assertEquals("8443", port)
        compose.onNodeWithText("Empty = default (443 for https, 80 for http)").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun badPort_isShownOnThePortField() {
        show(SettingsState(host = "pi.local", port = "70000", addressProblem = AddressProblem.BAD_PORT))
        compose.onNodeWithText("Port must be a number from 1 to 65535").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun httpChip_isOnlyUsableWithAllowPlainHttp() {
        show(SettingsState(allowPlainHttp = false))
        compose.onNodeWithTag("scheme_http").performScrollTo().assertIsNotEnabled()
        compose.onNodeWithTag("scheme_https").assertIsEnabled()
    }

    @Test
    fun httpChip_withAllowPlainHttp_selectsHttp() {
        var scheme = ""
        show(SettingsState(allowPlainHttp = true), actions = SettingsActions(onScheme = { scheme = it }))
        compose.onNodeWithTag("scheme_http").performScrollTo().performClick()
        assertEquals("http", scheme)
    }

    @Test
    fun tokenToggle_showsAndHidesTheText() {
        show()

        fun shownText() =
            SemanticsMatcher("shows the plain text") { node ->
                val text = node.config.firstOrNull { it.key == SemanticsProperties.EditableText }?.value
                val obfuscated = node.config.firstOrNull { it.key.name == "IsPasswordObfuscated" }?.value
                (text as? androidx.compose.ui.text.AnnotatedString)?.text == "my-secret" && obfuscated != true
            }
        compose.onNodeWithTag("token").performScrollTo().performTextInput("my-secret")
        compose.onNodeWithTag("token").assert(!shownText())
        compose.onNodeWithText("Show").performScrollTo().performClick()
        compose.onNodeWithTag("token").assert(shownText())
        compose.onNodeWithText("Hide").performScrollTo().performClick()
        compose.onNodeWithTag("token").assert(!shownText())
    }

    @Test
    fun theTokenText_isNotInSavedInstanceState_andTheRevealIsReset() {
        val restoration =
            androidx.compose.ui.test.junit4
                .StateRestorationTester(compose)
        restoration.setContent { TrackkyTheme { SettingsScreen(SettingsState(), "", SettingsActions()) } }
        compose.onNodeWithTag("token").performScrollTo().performTextInput("my-secret")
        compose.onNodeWithText("Show").performScrollTo().performClick()
        restoration.emulateSavedInstanceStateRestore()
        compose.waitForIdle()
        compose.onNodeWithTag("token").assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Password))
        compose.onNodeWithTag("token").assert(
            SemanticsMatcher("has no text") { node ->
                val text = node.config.firstOrNull { it.key == SemanticsProperties.EditableText }?.value
                (text as? androidx.compose.ui.text.AnnotatedString)?.text.orEmpty().isEmpty()
            },
        )
        compose.onNodeWithText("Show").assertExists()
    }

    @Test
    fun intervalChoices_areListed_andPickingOneReportsIt() {
        var picked: SyncInterval? = null
        show(SettingsState(interval = SyncInterval.HOUR_1), actions = SettingsActions(onInterval = { picked = it }))
        for (key in listOf(
            "15m",
            "30m",
            "1h",
            "6h",
            "manual",
        )) {
            compose.onNodeWithTag("interval_$key").performScrollTo().assertExists()
        }
        compose.onNodeWithTag("interval_1h").assert(SemanticsMatcher.expectValue(SemanticsProperties.Selected, true))
        compose.onNodeWithTag("interval_manual").performScrollTo().performClick()
        assertEquals(SyncInterval.MANUAL, picked)
    }

    @Test
    fun remoteFields_areShown_andReportInput() {
        var host = ""
        show(SettingsState(remoteHost = "100.64.1.2"), actions = SettingsActions(onRemoteHost = { host = it }))
        compose.onNodeWithTag("remote_host").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("remote_host").performTextInput("9")
        assertTrue(host, host.contains("9") && host.contains("100.64.1.2"))
        compose.onNodeWithTag("remote_port").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun theStatus_namesTheAddressUsedLast() {
        show(SettingsState(lastVia = se.trackky.sync.Via.HOME))
        compose.onNodeWithText("Last synced via home").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("last_via").assertIsDisplayed()
    }

    @Test
    fun theStatus_namesTheRemoteAddress() {
        show(SettingsState(lastVia = se.trackky.sync.Via.REMOTE))
        compose.onNodeWithText("Last synced via remote").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun theStatus_hasNoViaLine_beforeTheFirstSync() {
        show(SettingsState())
        compose.onNodeWithTag("last_via").assertDoesNotExist()
    }

    @Test
    fun aRemoteProblem_isShownUnderTheField() {
        show(SettingsState(remoteHost = "x", remoteProblem = AddressProblem.EXTRA_PARTS))
        compose
            .onNodeWithText(
                "Use only scheme, host and port, no path, login or query",
            ).performScrollTo()
            .assertIsDisplayed()
    }

    @Test
    fun thePermissionNotice_isAtTheTopOfTheConnectionPage_aboveTheFirstHeading() {
        show(SettingsState(permissionDenied = true))
        val notice =
            compose
                .onNodeWithTag("permission_denied")
                .fetchSemanticsNode()
                .positionInRoot.y
        val heading =
            compose
                .onNodeWithTag("heading_connection_info")
                .fetchSemanticsNode()
                .positionInRoot.y
        assertTrue("notice at $notice, heading at $heading", notice < heading)
    }

    @Test
    fun saveAndTest_sitInConnectionInfo_andSyncNowAndTheSwitchInSync() {
        show(SettingsState(enabled = true))
        for (tag in listOf("save", "test")) {
            compose.onNodeWithTag(tag).assert(hasAnyAncestor(hasTestTag("section_connection_info")))
        }
        for (tag in listOf("sync_on", "sync_now", "interval_manual", "last_success")) {
            compose.onNodeWithTag(tag).assert(hasAnyAncestor(hasTestTag("section_connection_sync")))
        }
        compose.onNodeWithTag("save").assert(!hasAnyAncestor(hasTestTag("section_connection_sync")))
    }

    @Test
    fun syncNotices_showInSync_andSaveNotices_inConnectionInfo() {
        show(SettingsState(notice = Notice.Saved))
        compose.onNodeWithTag("notice").assert(hasAnyAncestor(hasTestTag("section_connection_info")))
    }

    @Test
    fun syncNow_noticeShowsInTheSyncSection() {
        show(SettingsState(notice = Notice.SyncOk))
        compose.onNodeWithTag("notice").assert(hasAnyAncestor(hasTestTag("section_connection_sync")))
    }

    @Test
    fun switchAndInterval_reportAtOnce_withoutSave() {
        var enabled: Boolean? = null
        var interval: SyncInterval? = null
        var saved = 0
        show(
            SettingsState(),
            actions =
                SettingsActions(
                    onEnabled = { enabled = it },
                    onInterval = { interval = it },
                    onSave = { saved++ },
                ),
        )
        compose.onNodeWithTag("sync_on").performScrollTo().performClick()
        compose.onNodeWithTag("interval_manual").performScrollTo().performClick()
        assertEquals(true, enabled)
        assertEquals(SyncInterval.MANUAL, interval)
        assertEquals(0, saved)
    }
}
