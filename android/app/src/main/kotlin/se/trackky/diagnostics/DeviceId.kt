package se.trackky.diagnostics

import java.io.File
import java.util.UUID

/**
 * A random id for this installation, created on first use. Stored in the no-backup directory, so a
 * restored backup gets a new id instead of two phones sharing one. The sync task sends it as the device.
 */
class DeviceId(
    private val file: File,
    private val newId: () -> String = { UUID.randomUUID().toString() },
) {
    @Synchronized
    fun get(): String {
        val existing = runCatching { file.readText().trim() }.getOrNull()
        if (!existing.isNullOrEmpty()) return existing
        val id = newId()
        file.parentFile?.mkdirs()
        file.writeText(id)
        return id
    }
}
