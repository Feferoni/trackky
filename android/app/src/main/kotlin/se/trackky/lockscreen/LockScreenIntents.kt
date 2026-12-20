package se.trackky.lockscreen

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import se.trackky.MainActivity

/** The intents behind the notification. All explicit; every PendingIntent is immutable. */
object LockScreenIntents {
    const val ACTION_TAP = "se.trackky.action.LOCKSCREEN_TAP"
    const val EXTRA_TRACKER_ID = "se.trackky.extra.TRACKER_ID"

    fun tapIntent(
        context: Context,
        trackerId: String,
    ): Intent =
        Intent(context, LockScreenTapReceiver::class.java)
            .setAction(ACTION_TAP)
            // Makes the intent of every tracker distinct, so the system keeps one PendingIntent per button.
            .setData(Uri.fromParts("trackky", "lockscreen-tap", trackerId))
            .putExtra(EXTRA_TRACKER_ID, trackerId)

    fun tapPendingIntent(
        context: Context,
        trackerId: String,
    ): PendingIntent =
        PendingIntent.getBroadcast(
            context,
            0,
            tapIntent(context, trackerId),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

    fun openAppPendingIntent(context: Context): PendingIntent =
        PendingIntent.getActivity(
            context,
            0,
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
}
