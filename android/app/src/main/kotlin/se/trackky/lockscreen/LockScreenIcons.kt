package se.trackky.lockscreen

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import androidx.core.graphics.createBitmap
import androidx.core.graphics.withClip
import se.trackky.R
import se.trackky.icons.CustomIcons
import se.trackky.icons.IconFiles
import se.trackky.icons.TrackerIcons

/** Draws the round icon buttons: a disc in the tracker's colour with its icon (or a check mark) on top. */
object LockScreenIcons {
    private const val INSET = 0.24f

    fun render(
        context: Context,
        iconKey: String,
        color: Int,
        checked: Boolean,
        sizePx: Int,
    ): Bitmap {
        val bitmap = createBitmap(sizePx, sizePx)
        val canvas = Canvas(bitmap)
        val disc = color or OPAQUE
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = disc }
        val r = sizePx / 2f
        canvas.drawCircle(r, r, r, paint)
        val inset = (sizePx * INSET).toInt()
        val custom =
            if (!checked && CustomIcons.isCustomKey(iconKey)) IconFiles.forContext(context).bitmap(iconKey) else null
        if (custom != null) {
            val clip = Path().apply { addCircle(r, r, r - inset / 2f, Path.Direction.CW) }
            canvas.withClip(clip) {
                drawBitmap(custom, null, RectF(inset / 2f, inset / 2f, sizePx - inset / 2f, sizePx - inset / 2f), paint)
            }
        } else {
            val res = if (checked) R.drawable.ic_ui_check else TrackerIcons.drawableFor(iconKey)
            ContextCompat.getDrawable(context, res)?.mutate()?.let { d ->
                d.setTint(if (ColorUtils.calculateLuminance(disc) > LIGHT_DISC) BLACK else WHITE)
                d.setBounds(inset, inset, sizePx - inset, sizePx - inset)
                d.draw(canvas)
            }
        }
        return bitmap
    }

    private const val OPAQUE = 0xFF000000.toInt()
    private const val BLACK = 0xFF000000.toInt()
    private const val WHITE = 0xFFFFFFFF.toInt()
    private const val LIGHT_DISC = 0.5
}
