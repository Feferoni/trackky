package se.trackky.icons

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import androidx.core.graphics.scale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import timber.log.Timber
import java.io.ByteArrayOutputStream
import java.io.IOException
import kotlin.math.max

/** Why a picked image was refused. */
enum class IconImportError { FILE_TOO_LARGE, DIMENSIONS_TOO_LARGE, NOT_AN_IMAGE, STORAGE_FAILED }

class IconImportException(
    val error: IconImportError,
    cause: Throwable? = null,
) : Exception(error.name, cause)

/** Decoding and re-encoding of an uploaded image; pure Android graphics, no files and no Uri. */
object IconProcessing {
    const val MAX_BYTES = 20L * 1024 * 1024
    const val MAX_DIMENSION = 8000

    /** The picked image is held (and cropped) at no more than this many pixels on its long side. */
    const val WORKING_MAX = 2048

    /**
     * Decodes [source] to a software bitmap, downsampled to at most [WORKING_MAX] on the long side.
     * [byteLength] is the size of the file when known. EXIF orientation is applied by the decoder.
     */
    fun decode(
        source: ImageDecoder.Source,
        byteLength: Long?,
    ): Bitmap {
        if (byteLength != null && byteLength > MAX_BYTES) throw IconImportException(IconImportError.FILE_TOO_LARGE)
        try {
            return ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                val longest = max(info.size.width, info.size.height)
                if (longest > MAX_DIMENSION) throw IconImportException(IconImportError.DIMENSIONS_TOO_LARGE)
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                if (longest > WORKING_MAX) decoder.setTargetSampleSize((longest + WORKING_MAX - 1) / WORKING_MAX)
            }
        } catch (e: IconImportException) {
            throw e
        } catch (e: IOException) {
            throw IconImportException(IconImportError.NOT_AN_IMAGE, e)
        } catch (e: RuntimeException) {
            throw IconImportException(IconImportError.NOT_AN_IMAGE, e)
        }
    }

    /** Crops [image] to [crop], scales it to [CustomIcons.SIZE_PX] square and encodes a PNG (no EXIF survives). */
    fun render(
        image: Bitmap,
        crop: CropRect,
    ): ByteArray {
        val size = crop.size.coerceIn(1, minOf(image.width, image.height))
        val left = crop.left.coerceIn(0, image.width - size)
        val top = crop.top.coerceIn(0, image.height - size)
        val square = Bitmap.createBitmap(image, left, top, size, size)
        val scaled = square.scale(CustomIcons.SIZE_PX, CustomIcons.SIZE_PX)
        val out = ByteArrayOutputStream()
        check(scaled.compress(Bitmap.CompressFormat.PNG, PNG_QUALITY, out)) { "PNG encoding failed" }
        return out.toByteArray()
    }

    private const val PNG_QUALITY = 100
}

sealed interface IconLoad {
    data class Loaded(
        val image: Bitmap,
    ) : IconLoad

    data class Failed(
        val error: IconImportError,
    ) : IconLoad
}

sealed interface IconSave {
    data class Saved(
        val key: String,
    ) : IconSave

    data class Failed(
        val error: IconImportError,
    ) : IconSave
}

/** What the editor needs to turn a picked image into a stored icon. */
interface IconImports {
    /** Reads and decodes the picked image. */
    suspend fun load(uri: Uri): IconLoad

    /** Crops, scales and stores [image]; the new key is `custom_<hex>`, the hash of the PNG. */
    suspend fun save(
        image: Bitmap,
        crop: CropRect,
    ): IconSave

    /** Removes a stored file that was never attached to a saved tracker. */
    fun discard(key: String)
}

/**
 * The real implementation. Logs sizes and reasons only: never the image and never the picker's Uri.
 */
class AndroidIconImports(
    context: Context,
    private val files: IconFiles = IconFiles.forContext(context),
    private val newKey: (ByteArray) -> String = CustomIcons::keyFor,
) : IconImports {
    private val resolver = context.applicationContext.contentResolver

    override suspend fun load(uri: Uri): IconLoad =
        withContext(Dispatchers.IO) {
            try {
                val length =
                    resolver.openAssetFileDescriptor(uri, "r")?.use { it.length }?.takeIf { it >= 0 }
                val image = IconProcessing.decode(ImageDecoder.createSource(resolver, uri), length)
                Timber.i("icon import decoded %dx%d bytes=%s", image.width, image.height, length ?: "unknown")
                IconLoad.Loaded(image)
            } catch (e: IconImportException) {
                Timber.w("icon import refused reason=%s", e.error)
                IconLoad.Failed(e.error)
            } catch (e: IOException) {
                Timber.w("icon import failed reason=%s", IconImportError.NOT_AN_IMAGE)
                IconLoad.Failed(IconImportError.NOT_AN_IMAGE)
            } catch (e: SecurityException) {
                Timber.w("icon import failed reason=%s", IconImportError.NOT_AN_IMAGE)
                IconLoad.Failed(IconImportError.NOT_AN_IMAGE)
            }
        }

    override suspend fun save(
        image: Bitmap,
        crop: CropRect,
    ): IconSave =
        withContext(Dispatchers.IO) {
            try {
                val png = IconProcessing.render(image, crop)
                val key = newKey(png)
                files.write(key, png)
                Timber.i("icon stored bytes=%d", png.size)
                IconSave.Saved(key)
            } catch (e: IOException) {
                Timber.w("icon store failed reason=%s", IconImportError.STORAGE_FAILED)
                IconSave.Failed(IconImportError.STORAGE_FAILED)
            } catch (e: IllegalStateException) {
                Timber.w("icon store failed reason=%s", IconImportError.STORAGE_FAILED)
                IconSave.Failed(IconImportError.STORAGE_FAILED)
            }
        }

    override fun discard(key: String) = files.delete(key)
}
