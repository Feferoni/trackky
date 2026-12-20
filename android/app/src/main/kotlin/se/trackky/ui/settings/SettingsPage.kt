package se.trackky.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

/** A request to scroll one section's heading into view; [done] is called once it has been scrolled to. */
class SectionScroll(
    val target: SettingsSection?,
    val done: () -> Unit,
)

val LocalSectionScroll = compositionLocalOf { SectionScroll(null) {} }

/** One area as a page: the sections in a column that scrolls as a whole. */
@Composable
fun SettingsPage(
    area: SettingsArea,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        modifier =
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp)
                .testTag("page_${area.key}"),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        content = content,
    )
}

/** A section of a page: a divider (except above the first), the heading, then [content]. */
@Composable
fun SettingsSectionBlock(
    section: SettingsSection,
    content: @Composable ColumnScope.() -> Unit,
) {
    val requester = remember { BringIntoViewRequester() }
    val scroll = LocalSectionScroll.current
    if (scroll.target == section) {
        LaunchedEffect(section) {
            requester.bringIntoView()
            scroll.done()
        }
    }
    Column(modifier = Modifier.testTag("section_${section.key}"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (!section.isFirst) HorizontalDivider(modifier = Modifier.padding(bottom = 4.dp))
        Text(
            stringResource(section.label),
            style = MaterialTheme.typography.titleLarge,
            modifier =
                Modifier
                    .bringIntoViewRequester(requester)
                    .semantics { heading() }
                    .testTag("heading_${section.key}"),
        )
        content()
    }
}

@Composable
fun ProvideSectionScroll(
    scroll: SectionScroll,
    content: @Composable () -> Unit,
) = CompositionLocalProvider(LocalSectionScroll provides scroll, content = content)
