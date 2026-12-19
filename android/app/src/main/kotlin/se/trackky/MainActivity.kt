package se.trackky

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import se.trackky.ui.nav.TrackkyNavHost
import se.trackky.ui.theme.TrackkyTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val container = (application as TrackkyApp).container
        setContent {
            TrackkyTheme { TrackkyNavHost(container) }
        }
    }
}
