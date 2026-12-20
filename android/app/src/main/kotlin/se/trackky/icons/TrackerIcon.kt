package se.trackky.icons

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The one way to draw a tracker's icon in the app. Bundled keys are tinted vectors; an uploaded key
 * (`custom_<hex>`) is drawn from its file in full colour. A key that is unknown, or an uploaded icon whose
 * file is missing (another device after sync), renders [TrackerIcons.FALLBACK_DRAWABLE].
 */
@Composable
fun TrackerIcon(
    key: String,
    modifier: Modifier = Modifier,
    size: Dp = 24.dp,
    tint: Color = LocalContentColor.current,
    contentDescription: String? = null,
) {
    val custom = if (CustomIcons.isCustomKey(key)) rememberCustomIcon(key) else null
    if (custom != null) {
        Image(
            bitmap = custom,
            contentDescription = contentDescription,
            modifier = modifier.size(size).clip(RoundedCornerShape(size / CORNER_DIVISOR)),
        )
    } else {
        Icon(
            painter = painterResource(TrackerIcons.drawableFor(key)),
            contentDescription = contentDescription,
            modifier = modifier.size(size),
            tint = tint,
        )
    }
}

private const val CORNER_DIVISOR = 5

@Composable
private fun rememberCustomIcon(key: String): ImageBitmap? {
    val files = IconFiles.forContext(LocalContext.current)
    val image by produceState<ImageBitmap?>(null, key) {
        value = withContext(Dispatchers.IO) { files.bitmap(key)?.asImageBitmap() }
    }
    return remember(image) { image }
}
