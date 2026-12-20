package se.trackky.sync

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import se.trackky.icons.CustomIcons
import se.trackky.icons.IconFiles
import timber.log.Timber
import java.io.IOException

/** What one icon pass did; only for logs and tests. */
data class IconSyncResult(
    val uploaded: Int = 0,
    val downloaded: Int = 0,
    /** Icons that could not be handled this time; the next sync tries them again. */
    val failed: Int = 0,
)

/**
 * After the tracker sync (task 028): uploads the local custom icons the server lacks and downloads the
 * ones that live trackers reference but this phone has no file for. Nothing is remembered between runs: the
 * next sync looks again, so a failure is simply retried. Failures never fail the sync itself, and no
 * image bytes or tokens are logged.
 */
class IconSync(
    private val files: IconFiles,
) {
    suspend fun run(
        api: SyncApi,
        token: String,
        keys: Collection<String>,
        newRequestId: () -> String,
    ): IconSyncResult {
        var uploaded = 0
        var downloaded = 0
        var failed = 0
        val wanted = keys.filter(CustomIcons::isCustomKey).distinct().take(MAX_PER_SYNC)
        for (key in wanted) {
            try {
                when (handle(api, token, key, newRequestId)) {
                    Outcome.UPLOADED -> uploaded++
                    Outcome.DOWNLOADED -> downloaded++
                    Outcome.NOTHING -> Unit
                    Outcome.SKIPPED -> failed++
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiFailure) {
                failed++
                Timber.w(
                    "icon sync: %s failed kind=%s detail=%s status=%s request=%s",
                    key,
                    e.kind.wireName,
                    e.detail,
                    e.httpStatus,
                    e.requestId,
                )
                // The same cause would hit every other icon: stop, the next sync retries all of them.
                if (e.kind != ErrorKind.BAD_REQUEST && e.kind != ErrorKind.SERVER) break
            } catch (e: IOException) {
                failed++
                Timber.w("icon sync: %s local file problem: %s", key, e.javaClass.simpleName)
            } catch (e: IllegalStateException) {
                failed++
                Timber.w("icon sync: %s local file problem: %s", key, e.javaClass.simpleName)
            }
        }
        if (uploaded + downloaded + failed > 0) {
            Timber.i("icon sync: uploaded=%d downloaded=%d failed=%d", uploaded, downloaded, failed)
        }
        return IconSyncResult(uploaded, downloaded, failed)
    }

    private enum class Outcome { UPLOADED, DOWNLOADED, NOTHING, SKIPPED }

    private suspend fun handle(
        api: SyncApi,
        token: String,
        key: String,
        newRequestId: () -> String,
    ): Outcome {
        val local = withContext(Dispatchers.IO) { files.read(key) }
        if (local != null) return upload(api, token, key, local, newRequestId)
        val bytes = api.getIcon(token, newRequestId(), key, MAX_ICON_BYTES.toLong()) ?: return Outcome.NOTHING
        if (!looksLikeIcon(bytes)) {
            Timber.w("icon sync: %s refused, the server sent something that is not a 192x192 PNG", key)
            return Outcome.SKIPPED
        }
        withContext(Dispatchers.IO) { files.write(key, bytes) }
        return Outcome.DOWNLOADED
    }

    private suspend fun upload(
        api: SyncApi,
        token: String,
        key: String,
        png: ByteArray,
        newRequestId: () -> String,
    ): Outcome {
        if (CustomIcons.keyFor(png) != key) {
            Timber.w("icon sync: %s is not named after its content, not uploaded", key)
            return Outcome.SKIPPED
        }
        if (png.size > MAX_ICON_BYTES) {
            Timber.w("icon sync: %s is %d bytes, over the %d byte limit, not uploaded", key, png.size, MAX_ICON_BYTES)
            return Outcome.SKIPPED
        }
        if (api.hasIcon(token, newRequestId(), key)) return Outcome.NOTHING
        api.putIcon(token, newRequestId(), key, png)
        return Outcome.UPLOADED
    }

    companion object {
        const val MAX_ICON_BYTES = 64 * 1024
        private const val MAX_PER_SYNC = 100
        private val MAGIC =
            byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 0x0D, 0x0A, 0x1A, 0x0A)
        private const val IHDR_WIDTH = 16
        private const val IHDR_HEIGHT = 20
        private const val IHDR_END = 24

        /** PNG magic, an IHDR chunk, and the exact icon size: checked before a downloaded file is stored. */
        fun looksLikeIcon(bytes: ByteArray): Boolean {
            if (bytes.size < IHDR_END || bytes.size > MAX_ICON_BYTES) return false
            if (!bytes.copyOfRange(0, MAGIC.size).contentEquals(MAGIC)) return false
            if (String(bytes, 12, 4, Charsets.US_ASCII) != "IHDR") return false
            return int(bytes, IHDR_WIDTH) == CustomIcons.SIZE_PX && int(bytes, IHDR_HEIGHT) == CustomIcons.SIZE_PX
        }

        private fun int(
            b: ByteArray,
            at: Int,
        ): Int =
            ((b[at].toInt() and 0xFF) shl 24) or ((b[at + 1].toInt() and 0xFF) shl 16) or
                ((b[at + 2].toInt() and 0xFF) shl 8) or (b[at + 3].toInt() and 0xFF)
    }
}
