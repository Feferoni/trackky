package se.trackky.ui.trackers

import androidx.compose.runtime.compositionLocalOf
import se.trackky.icons.IconImports

/** The icon importer for the tracker editor; null (the default) hides the "Upload" entry. */
val LocalIconImports = compositionLocalOf<IconImports?> { null }
