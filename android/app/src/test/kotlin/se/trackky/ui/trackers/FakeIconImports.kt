package se.trackky.ui.trackers

import android.graphics.Bitmap
import android.net.Uri
import se.trackky.icons.CropRect
import se.trackky.icons.IconImports
import se.trackky.icons.IconLoad
import se.trackky.icons.IconSave

/** Records what the editor asks of the importer; no files, no decoding. */
class FakeIconImports(
    var loadResult: IconLoad = IconLoad.Loaded(Bitmap.createBitmap(40, 20, Bitmap.Config.ARGB_8888)),
    var saveFails: Boolean = false,
) : IconImports {
    val loaded = mutableListOf<Uri>()
    val saved = mutableListOf<String>()
    val crops = mutableListOf<CropRect>()
    val discarded = mutableListOf<String>()
    private var counter = 0

    override suspend fun load(uri: Uri): IconLoad {
        loaded += uri
        return loadResult
    }

    override suspend fun save(
        image: Bitmap,
        crop: CropRect,
    ): IconSave {
        crops += crop
        if (saveFails) return IconSave.Failed(se.trackky.icons.IconImportError.STORAGE_FAILED)
        val key = "custom_" + (++counter).toString(16).padStart(32, '0')
        saved += key
        return IconSave.Saved(key)
    }

    override fun discard(key: String) {
        discarded += key
    }
}
