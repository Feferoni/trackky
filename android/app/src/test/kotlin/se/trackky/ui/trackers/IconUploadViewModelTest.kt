package se.trackky.ui.trackers

import android.net.Uri
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import se.trackky.FakeClock
import se.trackky.icons.CropRect
import se.trackky.icons.IconImportError
import se.trackky.icons.IconLoad
import se.trackky.ui.main.FakeTrackkyData
import se.trackky.ui.main.MainDispatcherRule
import se.trackky.ui.main.testTracker
import java.time.Instant
import java.time.ZoneId

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class IconUploadViewModelTest {
    @get:Rule val mainRule = MainDispatcherRule()

    private val clock = FakeClock(Instant.parse("2026-06-01T10:00:00Z"), ZoneId.of("UTC"))
    private val data = FakeTrackkyData(clock, listOf(testTracker("a", "Snus", 0)))
    private val imports = FakeIconImports()
    private val store = ViewModelStore()
    private var owned: TrackerEditViewModel? = null
    private val uri = Uri.parse("content://media/picker/1")

    private fun TestScope.edit(id: String? = null): TrackerEditViewModel {
        val vm =
            ViewModelProvider(
                store,
                TrackerEditViewModel.factory(data, id, imports),
            )[TrackerEditViewModel::class.java]
        owned = vm
        backgroundScope.launch { vm.state.collect {} }
        return vm
    }

    @Test
    fun withoutAnImporter_uploadIsNotOffered() =
        runTest(mainRule.dispatcher) {
            val vm = TrackerEditViewModel(data, null)
            backgroundScope.launch { vm.state.collect {} }
            assertFalse(vm.state.value.canUpload)
            vm.onImagePicked(uri) // ignored
            assertNull(vm.state.value.cropImage)
        }

    @Test
    fun pickedImage_opensTheCrop_thenConfirmSelectsTheNewIcon() =
        runTest(mainRule.dispatcher) {
            val vm = edit()
            assertTrue(vm.state.value.canUpload)
            vm.onImagePicked(uri)
            assertNotNull(vm.state.value.cropImage)

            vm.confirmCrop(CropRect(1, 2, 10))

            assertEquals(listOf(CropRect(1, 2, 10)), imports.crops)
            assertNull(vm.state.value.cropImage)
            assertEquals(imports.saved.single(), vm.state.value.icon)
            vm.setName("Mine")
            vm.save()
            assertEquals(
                imports.saved.single(),
                data.trackerList.value
                    .first { it.name == "Mine" }
                    .icon,
            )
            assertTrue(imports.discarded.isEmpty())
        }

    @Test
    fun cancelCrop_changesNothing() =
        runTest(mainRule.dispatcher) {
            val vm = edit()
            vm.onImagePicked(uri)
            vm.cancelCrop()
            assertNull(vm.state.value.cropImage)
            assertEquals(TrackerEditState.DEFAULT_ICON, vm.state.value.icon)
            assertTrue(imports.saved.isEmpty())
        }

    @Test
    fun refusedImage_showsTheReason_andCanBeDismissed() =
        runTest(mainRule.dispatcher) {
            imports.loadResult = IconLoad.Failed(IconImportError.FILE_TOO_LARGE)
            val vm = edit()
            vm.onImagePicked(uri)
            assertEquals(IconImportError.FILE_TOO_LARGE, vm.state.value.iconError)
            assertNull(vm.state.value.cropImage)
            vm.dismissIconError()
            assertNull(vm.state.value.iconError)
        }

    @Test
    fun storageFailure_isReported_andKeepsTheOldIcon() =
        runTest(mainRule.dispatcher) {
            imports.saveFails = true
            val vm = edit()
            vm.onImagePicked(uri)
            vm.confirmCrop(CropRect(0, 0, 10))
            assertEquals(IconImportError.STORAGE_FAILED, vm.state.value.iconError)
            assertEquals(TrackerEditState.DEFAULT_ICON, vm.state.value.icon)
        }

    @Test
    fun uploadingTwice_discardsTheFirstUnsavedFile() =
        runTest(mainRule.dispatcher) {
            val vm = edit()
            repeat(2) {
                vm.onImagePicked(uri)
                vm.confirmCrop(CropRect(0, 0, 10))
            }
            assertEquals(2, imports.saved.size)
            assertEquals(listOf(imports.saved[0]), imports.discarded)
            assertEquals(imports.saved[1], vm.state.value.icon)
        }

    @Test
    fun choosingABundledIcon_afterUploading_discardsTheUnsavedFile() =
        runTest(mainRule.dispatcher) {
            val vm = edit()
            vm.onImagePicked(uri)
            vm.confirmCrop(CropRect(0, 0, 10))
            vm.setIcon("coffee")
            assertEquals(imports.saved, imports.discarded)
            assertEquals("coffee", vm.state.value.icon)
        }

    @Test
    fun editorClosedWithoutSaving_discardsTheUpload() =
        runTest(mainRule.dispatcher) {
            val vm = edit()
            vm.onImagePicked(uri)
            vm.confirmCrop(CropRect(0, 0, 10))
            callOnCleared(vm)
            assertEquals(imports.saved, imports.discarded)
        }

    @Test
    fun editorClosedAfterSaving_keepsTheUpload() =
        runTest(mainRule.dispatcher) {
            val vm = edit()
            vm.setName("Mine")
            vm.onImagePicked(uri)
            vm.confirmCrop(CropRect(0, 0, 10))
            vm.save()
            callOnCleared(vm)
            assertTrue(imports.discarded.isEmpty())
        }

    /** Ends the ViewModel's life the way the framework does. */
    private fun callOnCleared(vm: TrackerEditViewModel) {
        assertTrue(vm === owned)
        store.clear()
    }
}
