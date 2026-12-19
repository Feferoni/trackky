package se.trackky.sync

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat

/** Whether the app may talk to hosts on the local network. Injected so the JVM tests can flip it. */
interface LocalNetworkAccess {
    fun isGranted(): Boolean
}

/**
 * `android.permission.ACCESS_LOCAL_NETWORK` is a runtime permission that exists since API 37; below that
 * nothing restricts the app, so it counts as granted.
 */
class AndroidLocalNetworkAccess(
    private val context: Context,
    private val sdkInt: Int = Build.VERSION.SDK_INT,
) : LocalNetworkAccess {
    override fun isGranted(): Boolean =
        sdkInt < FIRST_ENFORCING_SDK ||
            ContextCompat.checkSelfPermission(context, PERMISSION) == PackageManager.PERMISSION_GRANTED

    companion object {
        const val FIRST_ENFORCING_SDK = 37

        /** Same string as `Manifest.permission.ACCESS_LOCAL_NETWORK` (API 37); a literal keeps lint's InlinedApi quiet. */
        const val PERMISSION = "android.permission.ACCESS_LOCAL_NETWORK"
    }
}
