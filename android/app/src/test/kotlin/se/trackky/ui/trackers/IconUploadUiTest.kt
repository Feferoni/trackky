package se.trackky.ui.trackers

import android.net.Uri
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.core.app.ActivityOptionsCompat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import se.trackky.FakeClock
import se.trackky.icons.IconImportError
import se.trackky.icons.IconLoad
import se.trackky.ui.main.FakeTrackkyData
import se.trackky.ui.main.MainDispatcherRule
import se.trackky.ui.nav.TrackkyNavHost
import se.trackky.ui.theme.TrackkyTheme
import java.time.Instant
import java.time.ZoneId

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w400dp-h1000dp")
class IconUploadUiTest {
    @get:Rule(order = 0)
    val mainRule = MainDispatcherRule()

    @get:Rule(order = 1)
    val compose = createComposeRule()

    private val clock = FakeClock(Instant.parse("2026-06-01T10:00:00Z"), ZoneId.of("UTC"))
    private val data = FakeTrackkyData(clock, emptyList())
    private val imports = FakeIconImports()
    private val pickedUri = Uri.parse("content://media/picker/42")
    private val launched = mutableListOf<Any?>()

    /** A picker that answers every launch with [pickedUri] at once, like a user choosing the first photo. */
    private val fakePicker =
        object : ActivityResultRegistryOwner {
            override val activityResultRegistry =
                object : ActivityResultRegistry() {
                    override fun <I, O> onLaunch(
                        requestCode: Int,
                        contract: ActivityResultContract<I, O>,
                        input: I,
                        options: ActivityOptionsCompat?,
                    ) {
                        launched += input
                        dispatchResult(requestCode, pickedUri)
                    }
                }
        }

    private fun show() {
        compose.setContent {
            CompositionLocalProvider(
                LocalActivityResultRegistryOwner provides fakePicker,
                LocalIconImports provides imports,
            ) { TrackkyTheme { TrackkyNavHost(data) } }
        }
        compose.onNodeWithTag("add_tracker").performClick()
        compose.onNodeWithTag("name_field").performTextInput("Mine")
    }

    @Test
    fun upload_pick_crop_save_storesTheUploadedKey() {
        show()
        compose.onNodeWithTag("icon_upload").performClick()
        compose.waitForIdle()

        // The system photo picker is asked for images only.
        val request = launched.single() as androidx.activity.result.PickVisualMediaRequest
        assertEquals(ActivityResultContracts.PickVisualMedia.ImageOnly, request.mediaType)
        assertEquals(listOf(pickedUri), imports.loaded)

        compose.onNodeWithTag("crop_dialog").assertIsDisplayed()
        compose.onNodeWithTag("crop_confirm").performClick()
        compose.waitForIdle()

        assertEquals(1, imports.crops.size)
        // 40x20 image, unzoomed: the centred 20 px square.
        assertEquals(se.trackky.icons.CropRect(10, 0, 20), imports.crops.single())
        compose.onNodeWithTag("icon_custom").assertIsDisplayed()

        compose.onNodeWithTag("save").performClick()
        compose.waitForIdle()
        assertEquals(
            imports.saved.single(),
            data.trackerList.value
                .single { it.name == "Mine" }
                .icon,
        )
    }

    @Test
    fun cropCancel_keepsTheCurrentIcon() {
        show()
        compose.onNodeWithTag("icon_upload").performClick()
        compose.onNodeWithTag("crop_cancel").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("save").performClick()
        compose.waitForIdle()
        assertEquals(
            "star",
            data.trackerList.value
                .single()
                .icon,
        )
        assertEquals(0, imports.saved.size)
    }

    @Test
    fun refusedImage_showsAnError() {
        imports.loadResult = IconLoad.Failed(IconImportError.NOT_AN_IMAGE)
        show()
        compose.onNodeWithTag("icon_upload").performClick()
        compose.waitForIdle()
        assertNotNull(compose.onNodeWithTag("icon_error").assertIsDisplayed())
    }

    @Test
    fun withoutAnImporter_noUploadEntry() {
        compose.setContent { TrackkyTheme { TrackkyNavHost(data) } }
        compose.onNodeWithTag("add_tracker").performClick()
        compose.onNodeWithTag("icon_upload").assertDoesNotExist()
    }
}
