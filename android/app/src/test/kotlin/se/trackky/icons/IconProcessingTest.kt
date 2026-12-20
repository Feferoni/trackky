package se.trackky.icons

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.ImageDecoder
import android.media.ExifInterface
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class IconProcessingTest {
    @get:Rule val tmp = TemporaryFolder()

    /** [w] x [h]: left half red, right half blue. */
    private fun twoColor(
        w: Int,
        h: Int,
    ): Bitmap {
        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        for (x in 0 until w) for (y in 0 until h) b.setPixel(x, y, if (x < w / 2) Color.RED else Color.BLUE)
        return b
    }

    private fun encode(
        b: Bitmap,
        format: Bitmap.CompressFormat = Bitmap.CompressFormat.PNG,
    ): ByteArray = ByteArrayOutputStream().also { b.compress(format, 100, it) }.toByteArray()

    private fun decode(
        bytes: ByteArray,
        length: Long? = bytes.size.toLong(),
    ) = IconProcessing.decode(ImageDecoder.createSource(ByteBuffer.wrap(bytes)), length)

    private fun refused(block: () -> Unit): IconImportError {
        try {
            block()
        } catch (e: IconImportException) {
            return e.error
        }
        fail("expected the image to be refused")
        error("unreachable")
    }

    @Test
    fun decodeCropScale_producesA192PngOfTheChosenRegion() {
        val image = decode(encode(twoColor(400, 200)))
        assertEquals(400, image.width)

        val leftSquare = IconProcessing.render(image, CropRect(0, 0, 200))
        val out = ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(leftSquare)))
        assertEquals(CustomIcons.SIZE_PX, out.width)
        assertEquals(CustomIcons.SIZE_PX, out.height)
        assertEquals(Color.RED, out.getPixel(10, 10))
        assertEquals(Color.RED, out.getPixel(180, 180))

        val rightSquare = IconProcessing.render(image, CropRect(200, 0, 200))
        val out2 = ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(rightSquare)))
        assertEquals(Color.BLUE, out2.getPixel(10, 10))
    }

    @Test
    fun output_isPng_withoutExifOrGps() {
        val file = tmp.newFile("photo.jpg")
        file.writeBytes(encode(twoColor(300, 300), Bitmap.CompressFormat.JPEG))
        ExifInterface(file.path).apply {
            setAttribute(ExifInterface.TAG_GPS_LATITUDE, "59/1,19/1,0/1")
            setAttribute(ExifInterface.TAG_GPS_LATITUDE_REF, "N")
            setAttribute(ExifInterface.TAG_MAKE, "SecretCam")
            saveAttributes()
        }
        assertTrue("fixture should carry EXIF", String(file.readBytes(), Charsets.ISO_8859_1).contains("SecretCam"))

        val image = decode(file.readBytes())
        val png = IconProcessing.render(image, CropRect(0, 0, 300))

        assertEquals(listOf(0x89, 0x50, 0x4E, 0x47), png.take(4).map { it.toInt() and 0xFF })
        val text = String(png, Charsets.ISO_8859_1)
        assertFalse(text.contains("Exif"))
        assertFalse(text.contains("SecretCam"))
        assertFalse(text.contains("eXIf"))
    }

    @Test
    fun largeImages_areDownsampledForWorking() {
        val image = decode(encode(Bitmap.createBitmap(5000, 100, Bitmap.Config.ARGB_8888)))
        assertTrue(maxOf(image.width, image.height) <= IconProcessing.WORKING_MAX)
    }

    @Test
    fun tooManyBytes_isRefused_beforeDecoding() {
        assertEquals(
            IconImportError.FILE_TOO_LARGE,
            refused { decode(encode(twoColor(10, 10)), IconProcessing.MAX_BYTES + 1) },
        )
    }

    @Test
    fun tooManyPixels_isRefused() {
        val wide = Bitmap.createBitmap(IconProcessing.MAX_DIMENSION + 1, 1, Bitmap.Config.ARGB_8888)
        assertEquals(IconImportError.DIMENSIONS_TOO_LARGE, refused { decode(encode(wide)) })
    }

    @Test
    fun exactlyTheLimits_areAccepted() {
        val wide = Bitmap.createBitmap(IconProcessing.MAX_DIMENSION, 1, Bitmap.Config.ARGB_8888)
        decode(encode(wide), IconProcessing.MAX_BYTES)
    }

    @Test
    fun nonImageBytes_areRefused() {
        assertEquals(IconImportError.NOT_AN_IMAGE, refused { decode("hello, I am not a picture".toByteArray()) })
        assertEquals(IconImportError.NOT_AN_IMAGE, refused { decode(ByteArray(0)) })
    }

    @Test
    fun store_writesAFileUnderANewCustomKey() {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        val files = IconFiles(tmp.newFolder("icons"))
        val imports = AndroidIconImports(ctx, files, newKey = { _ -> "custom_" + "0f".repeat(16) })
        val image = decode(encode(twoColor(64, 64)))
        val saved = kotlinx.coroutines.runBlocking { imports.save(image, CropRect(0, 0, 64)) }
        assertEquals(IconSave.Saved("custom_" + "0f".repeat(16)), saved)
        assertEquals(192, files.bitmap("custom_" + "0f".repeat(16))!!.width)
        imports.discard("custom_" + "0f".repeat(16))
        assertFalse(files.exists("custom_" + "0f".repeat(16)))
    }

    @Test
    fun store_defaultKeyIsTheHashOfTheStoredBytes() {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        val files = IconFiles(tmp.newFolder("icons2"))
        val imports = AndroidIconImports(ctx, files)
        val image = decode(encode(twoColor(64, 64)))
        val saved = kotlinx.coroutines.runBlocking { imports.save(image, CropRect(0, 0, 64)) } as IconSave.Saved
        assertEquals(CustomIcons.keyFor(files.read(saved.key)!!), saved.key)
        // The same picture and crop give the same key, so the upload is idempotent.
        val again = kotlinx.coroutines.runBlocking { imports.save(image, CropRect(0, 0, 64)) }
        assertEquals(saved, again)
    }
}
