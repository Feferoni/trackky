package se.trackky

import android.app.Application
import se.trackky.data.CompositeUpdater
import se.trackky.data.TrackkyDatabase
import se.trackky.data.TrackkyRepository
import se.trackky.data.WidgetUpdater
import se.trackky.diagnostics.AppInfo
import se.trackky.diagnostics.DefaultDiagnostics
import se.trackky.diagnostics.DeviceId
import se.trackky.diagnostics.DiagnosticsData
import se.trackky.diagnostics.DiagnosticsSource
import se.trackky.diagnostics.FileLastSyncStore
import se.trackky.diagnostics.LogSystem
import se.trackky.diagnostics.ShareLogs
import se.trackky.diagnostics.SyncLog
import se.trackky.tile.DataStoreTileSlotStore
import se.trackky.tile.TileActionHandler
import se.trackky.tile.TileSlotStore
import se.trackky.tile.TileUpdater
import se.trackky.widget.GlanceWidgetUpdater
import se.trackky.widget.WidgetTapHandler
import java.io.File

/** Manual DI: the app, widget and tile all get the same repository from here. */
class TrackkyApp : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        val logs = LogSystem(LogSystem.logsDir(this), SystemClock)
        logs.install(BuildConfig.DEBUG)
        container = AppContainer(this, logs = logs)
    }
}

class AppContainer(
    app: Application,
    val clock: Clock = SystemClock,
    logs: LogSystem = LogSystem(LogSystem.logsDir(app), clock),
) {
    private val database: TrackkyDatabase = TrackkyDatabase.create(app, clock)

    /** Redraws home-screen surfaces and Quick Settings tiles after any data change; sync reuse it by writing via [repository]. */
    val widgetUpdater: WidgetUpdater = CompositeUpdater(listOf(GlanceWidgetUpdater(app), TileUpdater(app)))

    val repository: TrackkyRepository =
        TrackkyRepository(database.trackerDao(), database.eventDao(), clock, widgetUpdater)

    val widgetTapHandler: WidgetTapHandler = WidgetTapHandler(repository, clock)

    val tileSlots: TileSlotStore = DataStoreTileSlotStore(app)

    val tileActionHandler: TileActionHandler = TileActionHandler(repository, tileSlots, clock)

    /** Sync (010) calls `syncLog.record(SyncRecord(...))` after every attempt; Diagnostics shows the last one. */
    val syncLog: SyncLog = SyncLog(FileLastSyncStore(File(logs.dir, "last_sync.properties")))

    /** Stable random id of this installation, for the sync API's device field and for diagnostics. */
    val deviceId: DeviceId = DeviceId(File(app.noBackupFilesDir, "device_id"))

    val diagnostics: DiagnosticsSource =
        DefaultDiagnostics(
            data = DiagnosticsData(database.trackerDao(), database.eventDao()),
            app =
                AppInfo(
                    appVersion = "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})",
                    buildType = BuildConfig.BUILD_TYPE,
                    androidVersion = "${android.os.Build.VERSION.RELEASE} (API ${android.os.Build.VERSION.SDK_INT})",
                    deviceModel = "${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}",
                ),
            deviceId = deviceId,
            syncLog = syncLog,
            logFile = logs.file,
            writer = logs.writer,
            shareDir = ShareLogs.shareDir(app),
            clock = clock,
        )
}
