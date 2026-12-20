package se.trackky.ui.trackers

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import se.trackky.R
import se.trackky.icons.CropRect
import se.trackky.icons.IconCrop

private val VIEWPORT = 280.dp

/** Square crop in plain Compose: drag to move, pinch to zoom; the square shown is what gets saved. */
@Composable
fun CropDialog(
    image: Bitmap,
    busy: Boolean,
    onConfirm: (CropRect) -> Unit,
    onCancel: () -> Unit,
) {
    var zoom by remember { mutableFloatStateOf(1f) }
    var panX by remember { mutableFloatStateOf(0f) }
    var panY by remember { mutableFloatStateOf(0f) }
    val viewportPx = with(LocalDensity.current) { VIEWPORT.toPx() }
    val picture = remember(image) { image.asImageBitmap() }
    Dialog(onDismissRequest = onCancel) {
        Column(
            modifier =
                Modifier
                    .width(VIEWPORT + 32.dp)
                    .padding(8.dp)
                    .testTag("crop_dialog"),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(stringResource(R.string.crop_title), style = MaterialTheme.typography.titleMedium)
            Box(
                modifier =
                    Modifier
                        .size(VIEWPORT)
                        .clipToBounds()
                        .border(2.dp, MaterialTheme.colorScheme.primary)
                        .testTag("crop_area")
                        .pointerInput(image) {
                            detectTransformGestures { _, pan, gestureZoom, _ ->
                                zoom = IconCrop.clampZoom(zoom * gestureZoom)
                                val (maxX, maxY) = IconCrop.maxPan(image.width, image.height, zoom, viewportPx)
                                panX = (panX + pan.x).coerceIn(-maxX, maxX)
                                panY = (panY + pan.y).coerceIn(-maxY, maxY)
                            }
                        },
            ) {
                Image(
                    bitmap = picture,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier =
                        Modifier
                            .size(VIEWPORT)
                            .graphicsLayer(scaleX = zoom, scaleY = zoom, translationX = panX, translationY = panY),
                )
            }
            Text(
                stringResource(R.string.crop_hint),
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.fillMaxWidth(),
            )
            Row(horizontalArrangement = Arrangement.End, modifier = Modifier.fillMaxWidth()) {
                TextButton(onClick = onCancel, modifier = Modifier.testTag("crop_cancel")) {
                    Text(stringResource(R.string.crop_cancel))
                }
                TextButton(
                    onClick = { onConfirm(IconCrop.rect(image.width, image.height, zoom, panX, panY, viewportPx)) },
                    enabled = !busy,
                    modifier = Modifier.testTag("crop_confirm"),
                ) { Text(stringResource(R.string.crop_use)) }
            }
        }
    }
}
