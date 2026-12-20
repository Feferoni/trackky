package se.trackky.ui.settings

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import se.trackky.R
import se.trackky.display.SettingsLayout
import timber.log.Timber

/** A link into Settings: [key] is the raw name it carried (it identifies the request), [target] where it lands. */
data class SettingsRequest(
    val key: String,
    val target: SettingsTarget,
)

/**
 * Settings: the four areas as a tab row (the default) or as a list that opens each area as a page, per [layout].
 * [request] (a deep link) picks the area and scrolls to a section, once per [SettingsRequest.key]. The chosen area
 * and, in list mode, whether its page is open survive rotation and process death.
 * [summary] is the one-line text under an area's name in the list.
 */
@Composable
fun SettingsHost(
    layout: SettingsLayout,
    request: SettingsRequest?,
    summary: @Composable (SettingsArea) -> String,
    content: @Composable (SettingsArea) -> Unit,
) {
    var areaKey by rememberSaveable { mutableStateOf(SettingsArea.DEFAULT.key) }
    var listOpen by rememberSaveable { mutableStateOf(false) }
    var handled by rememberSaveable { mutableStateOf<String?>(null) }
    var scrollKey by rememberSaveable { mutableStateOf<String?>(null) }
    var lastLayout by rememberSaveable { mutableStateOf(layout.key) }

    LaunchedEffect(request?.key) {
        if (request != null && request.key != handled) {
            handled = request.key
            Timber.d("Settings area: %s", request.target.area.key)
            areaKey = request.target.area.key
            listOpen = true
            scrollKey = request.target.section?.key
        }
    }
    // Switching the layout from Display lands on that area's page in list mode, not on the list root.
    LaunchedEffect(layout) {
        if (layout.key != lastLayout) {
            lastLayout = layout.key
            listOpen = layout == SettingsLayout.LIST
        }
    }

    val area = SettingsArea.fromKey(areaKey) ?: SettingsArea.DEFAULT
    val scroll = SectionScroll(SettingsSection.fromKey(scrollKey)?.takeIf { it.area == area }) { scrollKey = null }

    fun select(selected: SettingsArea) {
        Timber.d("Settings area: %s", selected.key)
        areaKey = selected.key
    }
    ProvideSectionScroll(scroll) {
        when (layout) {
            SettingsLayout.TABS -> {
                Column(modifier = Modifier.fillMaxSize()) {
                    PrimaryTabRow(selectedTabIndex = area.ordinal) {
                        SettingsArea.entries.forEach { a ->
                            Tab(
                                selected = a == area,
                                onClick = { select(a) },
                                text = { Text(stringResource(a.label)) },
                                modifier = Modifier.testTag("settings_tab_${a.key}"),
                            )
                        }
                    }
                    Column(modifier = Modifier.weight(1f).testTag("settings_content_${area.key}")) { content(area) }
                }
            }

            SettingsLayout.LIST -> {
                BackHandler(enabled = listOpen) { listOpen = false }
                if (listOpen) {
                    Column(modifier = Modifier.fillMaxSize()) {
                        AreaTopBar(area) { listOpen = false }
                        Column(modifier = Modifier.weight(1f).testTag("settings_content_${area.key}")) { content(area) }
                    }
                } else {
                    AreaList(summary) { a ->
                        select(a)
                        listOpen = true
                    }
                }
            }
        }
    }
}

@Composable
private fun AreaTopBar(
    area: SettingsArea,
    onBack: () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp),
    ) {
        IconButton(onClick = onBack, modifier = Modifier.testTag("settings_back")) {
            Icon(painterResource(R.drawable.ic_ui_arrow_back), stringResource(R.string.trackers_back))
        }
        Text(
            stringResource(area.label),
            style = MaterialTheme.typography.titleLarge,
            modifier = Modifier.semantics { heading() }.testTag("settings_area_title"),
        )
    }
}

/** The list root: one row per area with a one-line summary. */
@Composable
private fun AreaList(
    summary: @Composable (SettingsArea) -> String,
    onOpen: (SettingsArea) -> Unit,
) {
    Column(modifier = Modifier.fillMaxSize().testTag("settings_area_list")) {
        SettingsArea.entries.forEachIndexed { index, area ->
            if (index > 0) HorizontalDivider()
            Column(
                verticalArrangement = Arrangement.spacedBy(2.dp),
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 72.dp)
                        .clickable { onOpen(area) }
                        .padding(horizontal = 16.dp, vertical = 12.dp)
                        .testTag("settings_area_${area.key}"),
            ) {
                Text(stringResource(area.label), style = MaterialTheme.typography.titleMedium)
                Text(
                    summary(area),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("settings_summary_${area.key}"),
                )
            }
        }
    }
}
