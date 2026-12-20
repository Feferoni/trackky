package se.trackky.icons

import android.graphics.Bitmap
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode
import se.trackky.data.TrackerError
import se.trackky.data.TrackerRules
import java.io.ByteArrayOutputStream
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CustomIconsTest {
    @get:Rule val tmp = TemporaryFolder()

    private val key = "custom_" + "ab".repeat(16)

    private fun png(): ByteArray {
        val bmp = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888)
        val out = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
        return out.toByteArray()
    }

    @Test
    fun newKey_isCustomPlus32Hex_andFitsTheServerRule() {
        val k = CustomIcons.newKey(UUID.fromString("12345678-1234-1234-1234-1234567890ab"))
        assertEquals("custom_12345678123412341234" + "1234567890ab", k)
        assertTrue(CustomIcons.isCustomKey(k))
        assertTrue(Regex("[a-z0-9_]{1,64}").matches(k))
        assertTrue(Regex("[a-z0-9_]{1,64}").matches(CustomIcons.newKey()))
        assertNull(TrackerRules.iconError(k))
    }

    @Test
    fun malformedKeys_areNotCustomAndNotAllowed() {
        for (bad in listOf(
            "custom_",
            "custom_AB",
            "custom_" + "a".repeat(31),
            "custom_" + "a".repeat(33),
            "../custom_x",
            "custom_" + "g".repeat(32),
        )) {
            assertFalse(bad, CustomIcons.isCustomKey(bad))
            assertEquals(bad, TrackerError.ICON_INVALID, TrackerRules.iconError(bad))
        }
    }

    @Test
    fun files_writeReadDelete() {
        val files = IconFiles(tmp.newFolder("icons"))
        assertFalse(files.exists(key))
        assertNull(files.bitmap(key))
        files.write(key, png())
        assertTrue(files.exists(key))
        assertNotNull(files.bitmap(key))
        files.delete(key)
        assertFalse(files.exists(key))
        files.delete("star") // not a custom key: ignored
    }

    @Test
    fun file_refusesKeysThatCouldEscapeTheFolder() {
        val files = IconFiles(tmp.newFolder("icons"))
        runCatching { files.file("../x") }.let { assertTrue(it.isFailure) }
        assertFalse(files.exists("../x"))
    }

    @Test
    fun brokenFile_isTreatedAsMissingIcon() {
        val dir = tmp.newFolder("icons")
        val files = IconFiles(dir)
        java.io.File(dir, "$key.png").writeText("not a png")
        assertNull(files.bitmap(key))
    }

    @Test
    fun removeExcept_deletesOrphansAndStrayTempFiles_only() {
        val dir = tmp.newFolder("icons")
        val files = IconFiles(dir)
        val keep = "custom_" + "01".repeat(16)
        val orphan = "custom_" + "02".repeat(16)
        files.write(keep, png())
        files.write(orphan, png())
        java.io.File(dir, "custom_x.tmp").writeText("half")
        assertEquals(setOf(keep, orphan), files.keys())
        assertEquals(2, files.removeExcept(setOf(keep, "star")))
        assertEquals(setOf(keep), files.keys())
        assertEquals(0, files.removeExcept(setOf(keep)))
    }

    @Test
    fun forContext_usesFilesDirIcons() {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        assertEquals(java.io.File(ctx.filesDir, "icons"), IconFiles.forContext(ctx).dir)
    }
}
