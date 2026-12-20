package se.trackky.lockscreen

import android.content.Context
import android.os.Build
import androidx.core.app.NotificationManagerCompat

/** Whether the app may post notifications. */
interface NotificationPermission {
    fun isGranted(): Boolean

    /** True when the system can still show the permission dialog (Android 13+). */
    val canAsk: Boolean
}

class AndroidNotificationPermission(
    context: Context,
) : NotificationPermission {
    private val appContext = context.applicationContext

    override fun isGranted(): Boolean = NotificationManagerCompat.from(appContext).areNotificationsEnabled()

    override val canAsk: Boolean get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU

    companion object {
        const val PERMISSION = "android.permission.POST_NOTIFICATIONS"
    }
}

/** For tests and previews. */
class FakeNotificationPermission(
    var granted: Boolean = true,
    override val canAsk: Boolean = true,
) : NotificationPermission {
    override fun isGranted() = granted
}
