package se.trackky.widget

import android.content.Context
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.datastore.preferences.core.Preferences
import androidx.glance.ColorFilter
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.LocalContext
import androidx.glance.LocalSize
import androidx.glance.action.ActionParameters
import androidx.glance.action.actionParametersOf
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.lazy.LazyColumn
import androidx.glance.appwidget.provideContent
import androidx.glance.appwidget.state.getAppWidgetState
import androidx.glance.background
import androidx.glance.color.ColorProvider
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.RowScope
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.semantics.contentDescription
import androidx.glance.semantics.semantics
import androidx.glance.state.PreferencesGlanceStateDefinition
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextAlign
import androidx.glance.text.TextStyle
import kotlinx.coroutines.flow.first
import se.trackky.R
import se.trackky.TrackkyApp
import se.trackky.data.TrackkyData

/** Home-screen widget: one tap button per selected tracker, showing today's count. */
class TrackkyWidget : GlanceAppWidget() {
    override val stateDefinition = PreferencesGlanceStateDefinition
    override val sizeMode = SizeMode.Exact

    override suspend fun provideGlance(
        context: Context,
        id: GlanceId,
    ) {
        val container = (context.applicationContext as TrackkyApp).container
        MidnightScheduler.schedule(context, container.clock)
        val prefs = getAppWidgetState<Preferences>(context, PreferencesGlanceStateDefinition, id)
        val items = loadItems(container.repository, WidgetSelection.read(prefs))
        provideContent { WidgetContent(items) }
    }

    private suspend fun loadItems(
        data: TrackkyData,
        selected: Set<String>?,
    ): List<WidgetItem> {
        val trackers = data.trackers().first()
        val counts = trackers.associate { it.id to data.todayCount(it.id).first() }
        return buildWidgetItems(trackers, selected, counts)
    }
}

class TrackkyWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = TrackkyWidget()
}

/** Thin adapter from a Glance tap to [WidgetTapHandler]. Runs without opening the app. */
class LogTapCallback : ActionCallback {
    override suspend fun onAction(
        context: Context,
        glanceId: GlanceId,
        parameters: ActionParameters,
    ) {
        val trackerId = parameters[TRACKER_ID_KEY] ?: return
        val container = (context.applicationContext as TrackkyApp).container
        container.widgetTapHandler.onTap(trackerId)
    }
}

internal val TRACKER_ID_KEY = ActionParameters.Key<String>("tracker_id")

private val CELL_MIN_WIDTH = 88.dp
private val CELL_HEIGHT = 76.dp
private val GAP = 4.dp

private val WidgetBackground = ColorProvider(day = Color(0xFFF2F2F2), night = Color(0xFF1C1C1E))
private val WidgetText = ColorProvider(day = Color(0xFF1C1C1E), night = Color(0xFFF2F2F2))

@Composable
internal fun WidgetContent(items: List<WidgetItem>) {
    val width = LocalSize.current.width
    Box(
        modifier = GlanceModifier.fillMaxSize().background(WidgetBackground).padding(GAP),
        contentAlignment = Alignment.Center,
    ) {
        if (items.isEmpty()) {
            Text(
                text = stringRes(R.string.widget_empty),
                style = TextStyle(color = WidgetText, fontSize = 14.sp, textAlign = TextAlign.Center),
            )
        } else {
            val columns = columnsFor(width)
            val rows = items.chunked(columns)
            LazyColumn(modifier = GlanceModifier.fillMaxSize()) {
                rows.forEachIndexed { index, row ->
                    item(index.toLong()) {
                        Row(modifier = GlanceModifier.fillMaxWidth().padding(vertical = GAP / 2)) {
                            row.forEach { Cell(it) }
                            repeat(columns - row.size) { Spacer(GlanceModifier.defaultWeight()) }
                        }
                    }
                }
            }
        }
    }
}

internal fun columnsFor(width: Dp): Int = maxOf(1, (width / CELL_MIN_WIDTH).toInt())

@Composable
private fun RowScope.Cell(item: WidgetItem) {
    val content = ColorProvider(day = Color(contentColorFor(item.color)), night = Color(contentColorFor(item.color)))
    val description =
        LocalContext.current.resources.getQuantityString(
            R.plurals.widget_tracker_description,
            item.count,
            item.name,
            item.count,
        )
    Box(
        modifier =
            GlanceModifier
                .defaultWeight()
                .height(CELL_HEIGHT)
                .padding(horizontal = GAP / 2)
                .semantics { contentDescription = description },
    ) {
        Column(
            modifier =
                GlanceModifier
                    .fillMaxSize()
                    .background(ColorProvider(day = Color(item.color), night = Color(item.color)))
                    .cornerRadius(16.dp)
                    .padding(6.dp)
                    .clickable(actionRunCallback<LogTapCallback>(actionParametersOf(TRACKER_ID_KEY to item.id))),
            verticalAlignment = Alignment.CenterVertically,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Image(
                    provider = ImageProvider(item.iconRes),
                    contentDescription = null,
                    colorFilter = ColorFilter.tint(content),
                    modifier = GlanceModifier.size(22.dp),
                )
                Spacer(GlanceModifier.size(6.dp))
                Text(
                    text = item.count.toString(),
                    style = TextStyle(color = content, fontSize = 22.sp, fontWeight = FontWeight.Bold),
                )
            }
            Text(
                text = item.name,
                maxLines = 1,
                style = TextStyle(color = content, fontSize = 12.sp),
            )
        }
    }
}

@Composable
private fun stringRes(
    @StringRes id: Int,
    vararg args: Any,
): String = LocalContext.current.getString(id, *args)
