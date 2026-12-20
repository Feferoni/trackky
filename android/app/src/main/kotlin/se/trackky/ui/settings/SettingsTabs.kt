package se.trackky.ui.settings

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.PrimaryScrollableTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import se.trackky.R
import timber.log.Timber

/** The tabs of the Settings screen; [key] is what a deep link or the saved state names. */
enum class SettingsTab(
    val key: String,
    @StringRes val label: Int,
) {
    TRACKERS("trackers", R.string.settings_tab_trackers),
    TILES("tiles", R.string.settings_tab_tiles),
    LOCKSCREEN("lockscreen", R.string.settings_tab_lockscreen),
    DISPLAY("display", R.string.settings_tab_display),
    SYNC("sync", R.string.settings_tab_sync),
    DIAGNOSTICS("diagnostics", R.string.settings_tab_diagnostics),
    ;

    companion object {
        fun fromKey(key: String?): SettingsTab? = entries.firstOrNull { it.key == key }
    }
}

/**
 * Settings: a tab row on top and the selected tab's content below. [initialTab] is a request (e.g. from the
 * tile's deep link) and overrides the remembered tab whenever it changes.
 */
@Composable
fun SettingsTabs(
    initialTab: SettingsTab?,
    content: @Composable (SettingsTab) -> Unit,
) {
    var selected by rememberSaveable { mutableStateOf((initialTab ?: SettingsTab.TRACKERS).key) }
    LaunchedEffect(initialTab) { if (initialTab != null) selected = initialTab.key }
    val tab = SettingsTab.fromKey(selected) ?: SettingsTab.TRACKERS
    Column {
        PrimaryScrollableTabRow(selectedTabIndex = tab.ordinal, edgePadding = 8.dp) {
            SettingsTab.entries.forEach { t ->
                Tab(
                    selected = t == tab,
                    onClick = {
                        Timber.d("Settings tab: %s", t.key)
                        selected = t.key
                    },
                    text = { Text(stringResource(t.label)) },
                    modifier = Modifier.testTag("settings_tab_${t.key}"),
                )
            }
        }
        Column(modifier = Modifier.padding(top = 4.dp).testTag("settings_content_${tab.key}")) { content(tab) }
    }
}
