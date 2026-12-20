package se.trackky

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import se.trackky.ui.nav.TrackkyNavHost
import se.trackky.ui.theme.TrackkyTheme
import se.trackky.ui.trackers.LocalIconImports

class MainActivity : ComponentActivity() {
    /** A screen to open on top of the main one, set by Quick Settings tiles; consumed by the nav host. */
    private val requestedRoute = mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (savedInstanceState == null) requestedRoute.value = intent?.getStringExtra(EXTRA_ROUTE)
        val container = (application as TrackkyApp).container
        container.lockScreenNotifier.show()
        setContent {
            TrackkyTheme {
                CompositionLocalProvider(LocalIconImports provides container.iconImports) {
                    TrackkyNavHost(container, requestedRoute.value) { requestedRoute.value = null }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        requestedRoute.value = intent.getStringExtra(EXTRA_ROUTE)
    }

    companion object {
        const val EXTRA_ROUTE = "se.trackky.extra.ROUTE"
    }
}
