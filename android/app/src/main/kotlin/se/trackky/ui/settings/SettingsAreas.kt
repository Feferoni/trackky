package se.trackky.ui.settings

import androidx.annotation.StringRes
import se.trackky.R

/** The four areas of Settings; [key] is what a deep link or the saved state names. */
enum class SettingsArea(
    val key: String,
    @StringRes val label: Int,
) {
    TRACKERS("trackers", R.string.settings_area_trackers),
    DISPLAY("display", R.string.settings_area_display),
    CONNECTION("connection", R.string.settings_area_connection),
    INFO("info", R.string.settings_area_info),
    ;

    companion object {
        val DEFAULT = TRACKERS

        fun fromKey(key: String?): SettingsArea? = entries.firstOrNull { it.key == key }
    }
}

/** A headed section of an area page, in page order. */
enum class SettingsSection(
    val key: String,
    val area: SettingsArea,
    @StringRes val label: Int,
) {
    ACTIVE("active", SettingsArea.TRACKERS, R.string.settings_section_active),
    HIDDEN("hidden", SettingsArea.TRACKERS, R.string.settings_section_hidden),
    GENERAL("general", SettingsArea.DISPLAY, R.string.settings_section_general),
    LOCKSCREEN("lockscreen", SettingsArea.DISPLAY, R.string.settings_section_lockscreen),
    TILES("tiles", SettingsArea.DISPLAY, R.string.settings_section_tiles),
    CONNECTION_INFO("connection_info", SettingsArea.CONNECTION, R.string.settings_section_connection_info),
    SYNC("connection_sync", SettingsArea.CONNECTION, R.string.settings_section_sync),
    APP_INFO("app_info", SettingsArea.INFO, R.string.settings_section_app_info),
    LOGS("logs", SettingsArea.INFO, R.string.settings_section_logs),
    ;

    /** True for the first section of its area page: it has no divider above it. */
    val isFirst: Boolean get() = entries.first { it.area == area } == this

    companion object {
        fun fromKey(key: String?): SettingsSection? = entries.firstOrNull { it.key == key }
    }
}

/** Where a link into Settings lands: an area, and optionally a section whose heading is scrolled into view. */
data class SettingsTarget(
    val area: SettingsArea,
    val section: SettingsSection? = null,
)

object SettingsLinks {
    /** The tab keys of the six-tab Settings, which pinned shortcuts and saved state may still name. */
    private val legacy: Map<String, SettingsTarget> =
        mapOf(
            "trackers" to SettingsTarget(SettingsArea.TRACKERS),
            "tiles" to SettingsTarget(SettingsArea.DISPLAY, SettingsSection.TILES),
            "lockscreen" to SettingsTarget(SettingsArea.DISPLAY, SettingsSection.LOCKSCREEN),
            "display" to SettingsTarget(SettingsArea.DISPLAY, SettingsSection.GENERAL),
            "sync" to SettingsTarget(SettingsArea.CONNECTION, SettingsSection.CONNECTION_INFO),
            "diagnostics" to SettingsTarget(SettingsArea.INFO),
        )

    /** Every key a link may carry: the old tab keys, the area keys and the section keys. */
    val keys: Set<String> =
        legacy.keys + SettingsArea.entries.map { it.key } + SettingsSection.entries.map { it.key }

    /** The target for [key], or null when it names nothing known (the caller then opens the default area). */
    fun resolve(key: String?): SettingsTarget? =
        legacy[key]
            ?: SettingsArea.fromKey(key)?.let { SettingsTarget(it) }
            ?: SettingsSection.fromKey(key)?.let { SettingsTarget(it.area, it) }
}
