package se.trackky.lockscreen

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.widget.RemoteViews
import androidx.core.app.NotificationCompat
import se.trackky.R
import se.trackky.display.TimeFormatter
import java.time.Instant

/** Builds the lock-screen notification and its channel. */
class LockScreenNotificationFactory(
    context: Context,
    private val formatter: TimeFormatter,
) {
    private val context = context.applicationContext

    /** No sound, vibration, lights or badge; DEFAULT importance keeps it in the lock screen's alerting section. */
    fun ensureChannel(manager: NotificationManager) {
        val channel =
            NotificationChannel(
                CHANNEL,
                context.getString(R.string.lockscreen_channel_name),
                NotificationManager.IMPORTANCE_DEFAULT,
            ).apply {
                setSound(null, null)
                enableVibration(false)
                enableLights(false)
                setShowBadge(false)
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            }
        manager.createNotificationChannel(channel)
    }

    fun build(model: LockScreenModel): Notification =
        NotificationCompat
            .Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_sym_check_circle)
            .setStyle(NotificationCompat.DecoratedCustomViewStyle())
            .setCustomContentView(views(model, expanded = false))
            .setCustomBigContentView(views(model, expanded = true))
            .setContentIntent(LockScreenIntents.openAppPendingIntent(context))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .build()

    fun views(
        model: LockScreenModel,
        expanded: Boolean,
    ): RemoteViews {
        val root =
            RemoteViews(
                context.packageName,
                if (expanded) R.layout.lockscreen_expanded else R.layout.lockscreen_collapsed,
            )
        val density = context.resources.displayMetrics.density
        val iconPx = ((if (expanded) LARGE_DP else SMALL_DP) * density).toInt()
        for (b in model.buttons) {
            val v =
                RemoteViews(
                    context.packageName,
                    if (expanded) R.layout.lockscreen_button_large else R.layout.lockscreen_button_small,
                )
            v.setImageViewBitmap(
                R.id.lockscreen_icon,
                LockScreenIcons.render(context, b.icon, b.color, b.checked, iconPx),
            )
            v.setContentDescription(R.id.lockscreen_button, b.name)
            v.setOnClickPendingIntent(R.id.lockscreen_button, LockScreenIntents.tapPendingIntent(context, b.trackerId))
            if (expanded) fillText(v, b, model)
            root.addView(R.id.lockscreen_row, v)
        }
        return root
    }

    private fun fillText(
        v: RemoteViews,
        b: LockScreenButton,
        model: LockScreenModel,
    ) {
        v.setTextViewText(
            R.id.lockscreen_name,
            if (b.checked) context.getString(R.string.lockscreen_logged, b.name) else b.name,
        )
        if (!model.showCounts) {
            v.setViewVisibility(R.id.lockscreen_count, android.view.View.GONE)
            v.setViewVisibility(R.id.lockscreen_last, android.view.View.GONE)
            return
        }
        v.setTextViewText(R.id.lockscreen_count, countText(b.count))
        val last = b.lastMs
        if (last == null) {
            v.setViewVisibility(R.id.lockscreen_last, android.view.View.GONE)
        } else {
            val time = formatter.time(Instant.ofEpochMilli(last), model.zone)
            v.setTextViewText(R.id.lockscreen_last, context.getString(R.string.lockscreen_last, time))
        }
    }

    private fun countText(count: Int): String =
        context.resources.getQuantityString(R.plurals.lockscreen_count, count, count)

    companion object {
        const val CHANNEL = "lockscreen_buttons"
        const val NOTIFICATION_ID = 4020
        private const val SMALL_DP = 48
        private const val LARGE_DP = 56
    }
}
