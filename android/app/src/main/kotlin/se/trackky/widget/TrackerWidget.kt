package se.trackky.widget

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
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
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.provideContent
import androidx.glance.background
import androidx.glance.color.ColorProvider
import androidx.glance.currentState
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.layout.width
import androidx.glance.semantics.contentDescription
import androidx.glance.semantics.semantics
import androidx.glance.state.PreferencesGlanceStateDefinition
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextAlign
import androidx.glance.text.TextStyle
import kotlinx.coroutines.flow.Flow
import se.trackky.R
import se.trackky.TrackkyApp
import se.trackky.display.LocalTimeFormatter
import se.trackky.display.TimeFormatter
import se.trackky.icons.CustomIcons
import se.trackky.icons.IconFiles
import androidx.glance.unit.ColorProvider as GlanceColorProvider

/** Home-screen widget for one tracker: icon, today's count, and (when wide enough) name and last time. */
class TrackerWidget : GlanceAppWidget() {
    override val stateDefinition = PreferencesGlanceStateDefinition
    override val sizeMode = SizeMode.Exact

    override suspend fun provideGlance(
        context: Context,
        id: GlanceId,
    ) {
        val container = (context.applicationContext as TrackkyApp).container
        MidnightScheduler.schedule(context, container.clock)
        provideContent {
            val trackerId = currentState<Preferences>()[WidgetTracker.KEY]
            val flow = remember(trackerId) { widgetModelFlow(container.repository, trackerId) }
            CompositionLocalProvider(LocalTimeFormatter provides container.timeFormatter) { LiveWidget(flow) }
        }
    }
}

class TrackerWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = TrackerWidget()
}

/** Thin adapter from a Glance tap to [WidgetTapHandler]. Runs without opening the app. */
class LogTapCallback : ActionCallback {
    override suspend fun onAction(
        context: Context,
        glanceId: GlanceId,
        parameters: ActionParameters,
    ) {
        val trackerId = parameters[TRACKER_ID_KEY] ?: return
        val widgetId = GlanceAppWidgetManager(context).getAppWidgetId(glanceId)
        val container = (context.applicationContext as TrackkyApp).container
        container.widgetTapHandler.onTap(trackerId, widgetId)
    }
}

internal val TRACKER_ID_KEY = ActionParameters.Key<String>("tracker_id")

/** Collects [models] inside the composition, so the widget re-reads the data on every change. */
@Composable
internal fun LiveWidget(models: Flow<WidgetModel>) {
    val model by models.collectAsState(WidgetModel.Loading)
    WidgetContent(model)
}

private val WIDE_MIN_WIDTH = 110.dp
private val CUSTOM_ICON_SIZE = 28.dp

private val GreyBackground = ColorProvider(day = Color(0xFFBDBDBD), night = Color(0xFF3A3A3C))
private val GreyText = ColorProvider(day = Color(0xFF424242), night = Color(0xFFBDBDBD))

@Composable
internal fun WidgetContent(model: WidgetModel) {
    when (model) {
        WidgetModel.Loading -> Box(modifier = GlanceModifier.fillMaxSize()) {}
        WidgetModel.Removed -> RemovedContent()
        is WidgetModel.Tracker -> TrackerContent(model)
    }
}

@Composable
private fun RemovedContent() {
    val text = LocalContext.current.getString(R.string.widget_removed)
    Box(
        modifier =
            GlanceModifier
                .fillMaxSize()
                .background(GreyBackground)
                .cornerRadius(16.dp)
                .padding(4.dp)
                .semantics { contentDescription = text },
        contentAlignment = Alignment.Center,
    ) {
        Text(text, style = TextStyle(color = GreyText, fontSize = 11.sp, textAlign = TextAlign.Center))
    }
}

@Composable
private fun TrackerContent(item: WidgetModel.Tracker) {
    val wide = LocalSize.current.width >= WIDE_MIN_WIDTH
    val tint = Color(contentColorFor(item.color))
    val content = ColorProvider(day = tint, night = tint)
    val context = LocalContext.current
    val formatter = LocalTimeFormatter.current ?: remember(context) { TimeFormatter.phone(context) }
    val description =
        context.resources.getQuantityString(R.plurals.widget_tracker_description, item.count, item.name, item.count)
    val time = item.lastAt?.let { formatter.time(it.toLocalTime()) }
    Box(
        modifier =
            GlanceModifier
                .fillMaxSize()
                .background(ColorProvider(day = Color(item.color), night = Color(item.color)))
                .cornerRadius(16.dp)
                .padding(6.dp)
                .semantics { contentDescription = description }
                .clickable(actionRunCallback<LogTapCallback>(actionParametersOf(TRACKER_ID_KEY to item.id))),
        contentAlignment = Alignment.Center,
    ) {
        if (wide) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(item, content)
                Spacer(GlanceModifier.width(8.dp))
                Column {
                    Text(
                        item.name,
                        maxLines = 1,
                        style = TextStyle(color = content, fontSize = 13.sp, fontWeight = FontWeight.Medium),
                    )
                    Text(
                        item.count.toString(),
                        style = TextStyle(color = content, fontSize = 22.sp, fontWeight = FontWeight.Bold),
                    )
                    if (time != null) {
                        Text(time, maxLines = 1, style = TextStyle(color = content, fontSize = 11.sp))
                    }
                }
            }
        } else {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(item, content)
                Text(
                    item.count.toString(),
                    style = TextStyle(color = content, fontSize = 20.sp, fontWeight = FontWeight.Bold),
                )
            }
        }
    }
}

@Composable
private fun Icon(
    item: WidgetModel.Tracker,
    tint: GlanceColorProvider,
) {
    val context = LocalContext.current
    val custom =
        remember(item.iconKey) {
            if (CustomIcons.isCustomKey(item.iconKey)) IconFiles.forContext(context).bitmap(item.iconKey) else null
        }
    if (custom != null) {
        // An uploaded icon keeps its own colours.
        Image(
            provider = ImageProvider(custom),
            contentDescription = null,
            modifier = GlanceModifier.size(CUSTOM_ICON_SIZE).cornerRadius(4.dp),
        )
    } else {
        Image(
            provider = ImageProvider(item.iconRes),
            contentDescription = null,
            colorFilter = ColorFilter.tint(tint),
            modifier = GlanceModifier.size(22.dp),
        )
    }
}
