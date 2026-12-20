package se.trackky.sync

import android.annotation.SuppressLint
import android.content.Context
import android.net.ConnectivityManager

/**
 * Identifies the network the phone is on, for [AddressMemory]: the `ConnectivityManager` handle of the active
 * network (null when there is none or the app may not ask). It changes when the phone moves from Wi-Fi to
 * mobile data or to another Wi-Fi, so the address remembered for one network is not used on another.
 * Needs `ACCESS_NETWORK_STATE`; without it the id is always null and the choice is simply never reset.
 */
class AndroidNetworkId(
    context: Context,
) : () -> Long? {
    private val manager = context.applicationContext.getSystemService(ConnectivityManager::class.java)

    @SuppressLint("MissingPermission")
    override fun invoke(): Long? =
        try {
            manager?.activeNetwork?.networkHandle
        } catch (_: SecurityException) {
            null
        }
}
