package se.trackky.icons

import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * The one way to draw a tracker's icon, shared by the main screen, the editor and, later, the widget
 * and the quick-settings tile. Unknown keys render [TrackerIcons.FALLBACK_DRAWABLE].
 */
@Composable
fun TrackerIcon(
    key: String,
    modifier: Modifier = Modifier,
    size: Dp = 24.dp,
    tint: Color = LocalContentColor.current,
    contentDescription: String? = null,
) {
    Icon(
        painter = painterResource(TrackerIcons.drawableFor(key)),
        contentDescription = contentDescription,
        modifier = modifier.size(size),
        tint = tint,
    )
}
