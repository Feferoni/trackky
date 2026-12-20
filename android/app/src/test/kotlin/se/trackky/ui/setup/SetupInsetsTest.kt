package se.trackky.ui.setup

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import se.trackky.ui.theme.TrackkyTheme

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w411dp-h1200dp")
class SetupInsetsTest {
    @get:Rule val compose = createComposeRule()

    private val fake = WindowInsets(top = 48.dp, bottom = 32.dp)

    @Test
    fun scanner_previewStartsAtZero_andHintIsBelowTheCutout() {
        compose.setContent {
            TrackkyTheme { ScannerLayout(preview = { Box(Modifier.fillMaxSize()) }, insets = fake) }
        }
        val preview = compose.onNodeWithTag("scanner_preview").getUnclippedBoundsInRoot()
        val hint = compose.onNodeWithTag("scan_hint").getUnclippedBoundsInRoot()
        assertEquals(0.dp, preview.top)
        assertTrue("hint top ${hint.top}", hint.top >= 48.dp + 16.dp)
    }

    @Test
    fun confirmScreen_buttonsLieInsideTheSafeArea() {
        val state = SetupState(SetupStage.CONFIRM, host = "192.168.1.50", port = 8443, fingerprint = "AA:BB:CC")
        compose.setContent { TrackkyTheme { SetupScreen(state, SetupActions(), insets = fake) } }
        val root = compose.onRoot().getUnclippedBoundsInRoot()
        for (tag in listOf("setup_confirm", "setup_cancel")) {
            val b = compose.onNodeWithTag(tag).getUnclippedBoundsInRoot()
            assertTrue("$tag top ${b.top}", b.top >= 48.dp)
            assertTrue("$tag bottom ${b.bottom}", b.bottom <= root.bottom - 32.dp)
        }
    }

    @Test
    fun cameraDenied_contentIsBelowTheCutout() {
        compose.setContent { TrackkyTheme { CameraDenied(onTryAgain = {}, onCancel = {}, insets = fake) } }
        val b = compose.onNodeWithTag("camera_denied").getUnclippedBoundsInRoot()
        assertTrue("top ${b.top}", b.top >= 48.dp)
    }
}
