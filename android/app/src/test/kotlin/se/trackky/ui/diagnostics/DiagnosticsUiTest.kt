package se.trackky.ui.diagnostics

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import se.trackky.data.event
import se.trackky.diagnostics.AppInfo
import se.trackky.diagnostics.DbCounts
import se.trackky.diagnostics.DiagnosticsSnapshot
import se.trackky.diagnostics.SyncOutcome
import se.trackky.diagnostics.SyncRecord
import se.trackky.ui.theme.TrackkyTheme
import java.time.Instant

@RunWith(RobolectricTestRunner::class)
class DiagnosticsUiTest {
    @get:Rule val compose = createComposeRule()

    private val state =
        DiagnosticsState(
            loaded = true,
            snapshot =
                DiagnosticsSnapshot(
                    AppInfo("0.1.0 (1)", "debug", "14 (API 34)", "Google Pixel"),
                    "dev-1",
                    DbCounts(2, 10, 1),
                    listOf(event("e2", "a", 2000)),
                    SyncRecord(
                        Instant.parse("2026-12-19T12:00:00Z"),
                        "req-1",
                        SyncOutcome.OFFLINE,
                        "UnknownHostException",
                    ),
                ),
            logTail = listOf("2026-12-19T12:00:00.000Z I/Sync hello"),
        )

    @Test
    fun showsAppInfoCountsAndLog_underTheirHeadings_andNoLastSyncBlock() {
        compose.setContent { TrackkyTheme { DiagnosticsScreen(state, {}, {}) } }
        compose.onNodeWithText("Version 0.1.0 (1) (debug)").assertIsDisplayed()
        compose.onNodeWithText("Device id dev-1").assertIsDisplayed()
        compose.onNodeWithText("Trackers 2, entries 10, not yet synced 1").assertIsDisplayed()
        compose.onNodeWithTag("heading_app_info").assertIsDisplayed()
        compose.onNodeWithTag("heading_logs").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("2026-12-19T12:00:00.000Z I/Sync hello").performScrollTo().assertIsDisplayed()
        // The last sync is shown only in Connection → Sync → Status.
        compose.onNodeWithText("Last sync").assertDoesNotExist()
        compose.onNodeWithTag("last_sync").assertDoesNotExist()
    }

    @Test
    fun shareButton_reportsClick_andIsDisabledWhileBuilding() {
        var shared = 0
        compose.setContent { TrackkyTheme { DiagnosticsScreen(state, {}, { shared++ }) } }
        compose.onNodeWithTag("share_logs").performClick()
        assertEquals(1, shared)
    }

    @Test
    fun shareButton_disabledWhileSharing() {
        compose.setContent { TrackkyTheme { DiagnosticsScreen(state.copy(sharing = true), {}, {}) } }
        compose.onNodeWithTag("share_logs").assertIsNotEnabled()
    }

    @Test
    fun aLongBacklog_isCut_andSaysHowManyAreNotShown() {
        val many = (1..105).map { event("e$it", "a", 1000L + it) }
        val big = state.copy(snapshot = state.snapshot!!.copy(unsyncedEvents = many))
        compose.setContent { TrackkyTheme { DiagnosticsScreen(big, {}, {}) } }
        compose.onNodeWithText("…and 5 more not shown").performScrollTo().assertIsDisplayed()
    }
}
