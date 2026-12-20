package se.trackky.icons

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.File
import java.security.MessageDigest
import java.util.UUID

/** Key format and size of the icons a user uploads. A key is `custom_<32 hex>`, which fits the server's icon rule. */
object CustomIcons {
    const val PREFIX = "custom_"

    /** Side of the stored square PNG. */
    const val SIZE_PX = 192

    private val pattern = Regex("custom_[0-9a-f]{32}")

    fun isCustomKey(key: String): Boolean = pattern.matches(key)

    /**
     * The content-addressed key the server expects: `custom_` plus the first 32 hex characters of the
     * SHA-256 of [png]. The same bytes always give the same key, which makes an upload idempotent.
     */
    fun keyFor(png: ByteArray): String =
        PREFIX +
            MessageDigest
                .getInstance("SHA-256")
                .digest(png)
                .take(KEY_HASH_BYTES)
                .joinToString("") { "%02x".format(it) }

    private const val KEY_HASH_BYTES = 16

    /** A random key; kept for tests and for icons stored before keys became content-addressed (task 028). */
    fun newKey(id: UUID = UUID.randomUUID()): String = PREFIX + id.toString().replace("-", "")
}

/** Deletes the file behind an uploaded icon; the data layer uses it so it need not know about files. */
fun interface IconCleaner {
    fun delete(key: String)

    object None : IconCleaner {
        override fun delete(key: String) = Unit
    }
}

/** The app-private folder with the uploaded icons: `<dir>/<key>.png`. */
class IconFiles(
    val dir: File,
) : IconCleaner {
    /** The file for [key]; refuses anything but a well-formed custom key, so a key can never leave [dir]. */
    fun file(key: String): File {
        require(CustomIcons.isCustomKey(key)) { "not a custom icon key" }
        return File(dir, "$key.png")
    }

    /** Writes through a temp file, so a crash never leaves half a PNG under the final name. */
    fun write(
        key: String,
        png: ByteArray,
    ) {
        val target = file(key)
        dir.mkdirs()
        val tmp = File(dir, "$key.tmp")
        tmp.writeBytes(png)
        if (!tmp.renameTo(target)) {
            tmp.delete()
            error("could not store icon file")
        }
    }

    fun exists(key: String): Boolean = CustomIcons.isCustomKey(key) && file(key).isFile

    override fun delete(key: String) {
        if (CustomIcons.isCustomKey(key)) file(key).delete()
    }

    /** The decoded icon, or null when the file is missing (e.g. the tracker came from another device) or broken. */
    fun bitmap(key: String): Bitmap? {
        if (!exists(key)) return null
        return BitmapFactory.decodeFile(file(key).path)
    }

    /** The stored bytes, or null when there is no file. */
    fun read(key: String): ByteArray? = if (exists(key)) file(key).readBytes() else null

    /** Keys that currently have a file. */
    fun keys(): Set<String> =
        dir
            .listFiles()
            .orEmpty()
            .filter { it.isFile && it.extension == "png" && CustomIcons.isCustomKey(it.nameWithoutExtension) }
            .map { it.nameWithoutExtension }
            .toSet()

    /** Deletes every icon file whose key is not in [keep], plus stray temp files. Returns how many files went. */
    fun removeExcept(keep: Set<String>): Int {
        var removed = 0
        for (f in dir.listFiles().orEmpty()) {
            val stray = f.extension == "tmp" || (f.extension == "png" && f.nameWithoutExtension !in keep)
            if (stray && f.delete()) removed++
        }
        return removed
    }

    companion object {
        fun forContext(context: Context): IconFiles = IconFiles(File(context.filesDir, "icons"))
    }
}
