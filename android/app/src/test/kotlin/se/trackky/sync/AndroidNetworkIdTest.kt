package se.trackky.sync

import android.app.Application
import android.net.ConnectivityManager
import android.net.Network
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowConnectivityManager
import se.trackky.AppContainer
import se.trackky.SystemClock

@Implements(ConnectivityManager::class)
class DenyingConnectivityManager {
    @Implementation
    @Suppress("unused")
    fun getActiveNetwork(): Network = throw SecurityException("no ACCESS_NETWORK_STATE")
}

@RunWith(RobolectricTestRunner::class)
class AndroidNetworkIdTest {
    private val app: Application get() = ApplicationProvider.getApplicationContext()

    @Test
    fun activeNetwork_givesItsHandle() {
        val handle = app.getSystemService(ConnectivityManager::class.java).activeNetwork!!.networkHandle
        assertEquals(handle, AndroidNetworkId(app)())
    }

    @Test
    fun noActiveNetwork_givesTheNullFallback_everyTime() {
        val shadow = shadowOf(app.getSystemService(ConnectivityManager::class.java)) as ShadowConnectivityManager
        shadow.setActiveNetworkInfo(null)
        val id = AndroidNetworkId(app)
        assertNull(id())
        assertNull(id())
    }

    @Test
    @Config(shadows = [DenyingConnectivityManager::class])
    fun securityException_givesTheNullFallback_andDoesNotCrash() {
        val id = AndroidNetworkId(app)
        assertNull(id())
        assertNull(id())
    }

    @Test
    fun appContainer_wiresARealNetworkId() {
        val container = AppContainer(app, SystemClock)
        val factory = apiFactoryOf(container)
        assertTrue(factory is DefaultApiFactory)
        val memory = field(factory, "memory")
        val provider = field(memory, "networkId")
        assertNotNull(provider)
        assertTrue(provider is AndroidNetworkId)
    }

    private fun apiFactoryOf(container: AppContainer): Any = field(container.sync, "apiFactory")

    private fun field(
        target: Any,
        name: String,
    ): Any =
        target.javaClass
            .getDeclaredField(name)
            .apply { isAccessible = true }
            .get(target)!!
}
