package se.trackky.display

/** How the Settings areas are reached: a tab row (the default) or a list that opens each area as a page. */
enum class SettingsLayout(
    val key: String,
) {
    TABS("tabs"),
    LIST("list"),
    ;

    companion object {
        val DEFAULT = TABS

        fun fromKey(key: String?): SettingsLayout = entries.firstOrNull { it.key == key } ?: DEFAULT
    }
}
