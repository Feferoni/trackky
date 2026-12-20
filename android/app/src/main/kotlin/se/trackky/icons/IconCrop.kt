package se.trackky.icons

import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** A square region of the source image, in source pixels. */
data class CropRect(
    val left: Int,
    val top: Int,
    val size: Int,
)

/**
 * The crop UI shows the image "cover"-fitted in a square viewport, then zoomed by [zoom] (1 = the whole
 * short side visible) and panned by a pixel offset of the viewport. These functions turn that into the
 * region of the source image, so the gesture maths is testable without a screen.
 */
object IconCrop {
    const val MAX_ZOOM = 8f

    fun clampZoom(zoom: Float): Float = zoom.coerceIn(1f, MAX_ZOOM)

    /** Largest pan, in viewport pixels, that still keeps the viewport covered by the image. */
    fun maxPan(
        width: Int,
        height: Int,
        zoom: Float,
        viewport: Float,
    ): Pair<Float, Float> {
        val scale = viewport / min(width, height) * zoom
        return max(0f, (width * scale - viewport) / 2) to max(0f, (height * scale - viewport) / 2)
    }

    fun rect(
        width: Int,
        height: Int,
        zoom: Float,
        panX: Float,
        panY: Float,
        viewport: Float,
    ): CropRect {
        val z = clampZoom(zoom)
        val short = min(width, height)
        val scale = viewport / short * z
        val side = (short / z).coerceAtMost(short.toFloat())
        val (maxX, maxY) = maxPan(width, height, z, viewport)
        val cx = width / 2f - panX.coerceIn(-maxX, maxX) / scale
        val cy = height / 2f - panY.coerceIn(-maxY, maxY) / scale
        val size = side.roundToInt().coerceIn(1, short)
        val left = (cx - side / 2).roundToInt().coerceIn(0, width - size)
        val top = (cy - side / 2).roundToInt().coerceIn(0, height - size)
        return CropRect(left, top, size)
    }
}
