package se.trackky

import android.app.Application
import se.trackky.data.TrackkyDatabase
import se.trackky.data.TrackkyRepository
import se.trackky.data.WidgetUpdater
import se.trackky.widget.GlanceWidgetUpdater
import se.trackky.widget.WidgetTapHandler
import timber.log.Timber

/** Manual DI: the app, widget and tile all get the same repository from here. */
class TrackkyApp : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        if (BuildConfig.DEBUG) Timber.plant(Timber.DebugTree())
        container = AppContainer(this)
    }
}

class AppContainer(
    app: Application,
    val clock: Clock = SystemClock,
) {
    private val database: TrackkyDatabase = TrackkyDatabase.create(app, clock)

    /** Redraws home-screen surfaces after any data change; tile and sync reuse it by writing via [repository]. */
    val widgetUpdater: WidgetUpdater = GlanceWidgetUpdater(app)

    val repository: TrackkyRepository =
        TrackkyRepository(database.trackerDao(), database.eventDao(), clock, widgetUpdater)

    val widgetTapHandler: WidgetTapHandler = WidgetTapHandler(repository, clock)
}
