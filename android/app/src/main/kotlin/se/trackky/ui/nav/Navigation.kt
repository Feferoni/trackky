package se.trackky.ui.nav

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import se.trackky.AppContainer
import se.trackky.ui.main.MainRoute

object Routes {
    const val MAIN = "main"
}

/** A screen reachable from the top bar's overflow menu. */
data class OverflowEntry(
    val route: String,
    @StringRes val label: Int,
)

/**
 * Screens listed in the main screen's overflow menu. Later tasks (tracker editor, settings and sync,
 * diagnostics) add an entry here together with their `composable(...)` in [TrackkyNavHost]. The menu
 * is only shown when this list is not empty, so there are never dead items.
 */
val overflowEntries: List<OverflowEntry> = emptyList()

@Composable
fun TrackkyNavHost(container: AppContainer) {
    val nav = rememberNavController()
    NavHost(navController = nav, startDestination = Routes.MAIN) {
        composable(Routes.MAIN) {
            MainRoute(
                container = container,
                overflowEntries = overflowEntries,
                onNavigate = { route -> nav.navigate(route) },
            )
        }
        // Later tasks add their `composable(route) { ... }` destinations here.
    }
}
