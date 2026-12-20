package se.trackky.lockscreen

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import se.trackky.TrackkyApp
import timber.log.Timber

/** Not exported: only the notification's own PendingIntents reach it. */
class LockScreenTapReceiver : BroadcastReceiver() {
    override fun onReceive(
        context: Context,
        intent: Intent,
    ) {
        if (intent.action != LockScreenIntents.ACTION_TAP) return
        val id = intent.getStringExtra(LockScreenIntents.EXTRA_TRACKER_ID) ?: return
        val handler = (context.applicationContext as TrackkyApp).container.lockScreenTapHandler
        val pending: PendingResult? = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.Default).launch {
            try {
                handler.onTap(id)
            } catch (e: Exception) {
                Timber.e(e, "lock-screen tap failed")
            } finally {
                pending?.finish()
            }
        }
    }
}

/** Decides what the boot/update receiver does; only these two actions count. */
object LockScreenBoot {
    fun handle(
        action: String?,
        store: LockScreenStore,
        show: () -> Unit,
    ) {
        if (action != Intent.ACTION_BOOT_COMPLETED && action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        if (store.settings.value.enabled) show()
    }
}

/** Exported only because the system sends BOOT_COMPLETED and MY_PACKAGE_REPLACED; nothing else is handled. */
class LockScreenBootReceiver : BroadcastReceiver() {
    override fun onReceive(
        context: Context,
        intent: Intent,
    ) {
        val container = (context.applicationContext as TrackkyApp).container
        LockScreenBoot.handle(intent.action, container.lockScreenStore, container.lockScreenNotifier::show)
    }
}
