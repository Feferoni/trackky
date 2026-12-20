package se.trackky.data

import android.graphics.Bitmap
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode
import se.trackky.FakeClock
import se.trackky.icons.IconFiles
import java.io.ByteArrayOutputStream
import java.time.Instant
import java.time.ZoneOffset

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CustomIconLifecycleTest {
    @get:Rule val tmp = TemporaryFolder()

    private val clock = FakeClock(Instant.parse("2026-12-19T12:00:00Z"), ZoneOffset.UTC)
    private lateinit var db: TrackkyDatabase
    private lateinit var files: IconFiles
    private lateinit var repo: TrackkyRepository
    private val k1 = "custom_" + "a1".repeat(16)
    private val k2 = "custom_" + "b2".repeat(16)

    @Before
    fun setUp() {
        db = inMemoryDb(ApplicationProvider.getApplicationContext())
        files = IconFiles(tmp.newFolder("icons"))
        repo = TrackkyRepository(db.trackerDao(), db.eventDao(), clock, iconFiles = files)
        val png =
            ByteArrayOutputStream().also {
                Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, it)
            }
        for (k in listOf(k1, k2)) files.write(k, png.toByteArray())
    }

    @After
    fun tearDown() = db.close()

    private val color = TrackerColors.palette.first()

    @Test
    fun create_withUploadedKey_isAccepted_andKeepsTheFile() =
        runBlocking {
            assertTrue(repo.createTracker("Mine", k1, color) is TrackerResult.Saved)
            assertTrue(files.exists(k1))
        }

    @Test
    fun replacingTheIcon_removesTheOldFile_only() =
        runBlocking {
            val t = (repo.createTracker("Mine", k1, color) as TrackerResult.Saved).tracker
            repo.updateTracker(t.id, "Mine", k2, color)
            assertFalse(files.exists(k1))
            assertTrue(files.exists(k2))
            // Renaming without touching the icon keeps the file.
            repo.updateTracker(t.id, "Mine 2", k2, color)
            assertTrue(files.exists(k2))
            // Switching to a bundled icon drops the upload.
            repo.updateTracker(t.id, "Mine 2", "star", color)
            assertFalse(files.exists(k2))
        }

    @Test
    fun twoTrackersSharingOneContentAddressedFile_keepItUntilTheLastOneLetsGo() =
        runBlocking {
            val a = (repo.createTracker("A", k1, color) as TrackerResult.Saved).tracker
            val b = (repo.createTracker("B", k1, color) as TrackerResult.Saved).tracker
            repo.deleteTracker(a.id)
            assertTrue(files.exists(k1))
            repo.updateTracker(b.id, "B", "star", color)
            assertFalse(files.exists(k1))
        }

    @Test
    fun refusedUpdate_keepsTheOldFile() =
        runBlocking {
            val t = (repo.createTracker("Mine", k1, color) as TrackerResult.Saved).tracker
            val result = repo.updateTracker(t.id, "", k2, color)
            assertTrue(result is TrackerResult.Invalid)
            assertTrue(files.exists(k1))
        }

    @Test
    fun deletingTheTracker_removesItsFile() =
        runBlocking {
            val t = (repo.createTracker("Mine", k1, color) as TrackerResult.Saved).tracker
            repo.deleteTracker(t.id)
            assertFalse(files.exists(k1))
            assertTrue(files.exists(k2))
        }

    @Test
    fun orphanCleanup_keepsFilesOfLiveAndArchivedTrackers_dropsTheRest() =
        runBlocking {
            val t = (repo.createTracker("Mine", k1, color) as TrackerResult.Saved).tracker
            repo.setArchived(t.id, true)
            // k2 belongs to no tracker (an abandoned edit); a stray temp file too.
            java.io.File(files.dir, "custom_zz.tmp").writeText("x")
            assertEquals(2, repo.removeOrphanIcons(files))
            assertTrue(files.exists(k1))
            assertFalse(files.exists(k2))
        }

    @Test
    fun orphanCleanup_dropsTheFileOfATombstonedTracker() =
        runBlocking {
            db.trackerDao().insert(tracker("x").copy(icon = k1, deleted = true))
            repo.removeOrphanIcons(files)
            assertFalse(files.exists(k1))
        }

    @Test
    fun trackerWithMissingFile_isStillValid() =
        runBlocking {
            val missing = "custom_" + "cc".repeat(16)
            assertTrue(repo.createTracker("Other device", missing, color) is TrackerResult.Saved)
        }
}
