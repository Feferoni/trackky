package se.trackky

import android.app.Application
import android.content.Context
import android.text.format.DateFormat
import androidx.work.WorkManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import se.trackky.data.CompositeRedirects
import se.trackky.data.CompositeUpdater
import se.trackky.data.DuplicateMerger
import se.trackky.data.TrackerRedirects
import se.trackky.data.TrackkyDatabase
import se.trackky.data.TrackkyRepository
import se.trackky.data.WidgetUpdater
import se.trackky.diagnostics.AppInfo
import se.trackky.diagnostics.DefaultDiagnostics
import se.trackky.diagnostics.DeviceId
import se.trackky.diagnostics.DiagnosticsData
import se.trackky.diagnostics.DiagnosticsSource
import se.trackky.diagnostics.FileLastSyncStore
import se.trackky.diagnostics.LockScreenStatus
import se.trackky.diagnostics.LogSystem
import se.trackky.diagnostics.ShareLogs
import se.trackky.diagnostics.SyncLog
import se.trackky.display.DisplayServices
import se.trackky.display.SharedPrefsTimeFormatStore
import se.trackky.display.TimeFormatStore
import se.trackky.display.TimeFormatter
import se.trackky.icons.AndroidIconImports
import se.trackky.icons.IconFiles
import se.trackky.icons.IconImports
import se.trackky.lockscreen.AndroidNotificationPermission
import se.trackky.lockscreen.LockScreenNotifier
import se.trackky.lockscreen.LockScreenServices
import se.trackky.lockscreen.LockScreenStore
import se.trackky.lockscreen.LockScreenTapHandler
import se.trackky.lockscreen.SharedPrefsLockScreenStore
import se.trackky.sync.AndroidLocalNetworkAccess
import se.trackky.sync.AndroidNetworkId
import se.trackky.sync.DefaultApiFactory
import se.trackky.sync.EncryptedTokenStore
import se.trackky.sync.FilePinStore
import se.trackky.sync.RoomSyncLocal
import se.trackky.sync.SyncEngine
import se.trackky.sync.SyncPrefs
import se.trackky.sync.SyncRunner
import se.trackky.sync.SyncScheduler
import se.trackky.sync.SyncServices
import se.trackky.sync.SyncTrigger
import se.trackky.sync.TlsProbe
import se.trackky.tile.DataStoreTileSlotStore
import se.trackky.tile.TileActionHandler
import se.trackky.tile.TileSlotRedirects
import se.trackky.tile.TileSlotStore
import se.trackky.tile.TileUpdater
import se.trackky.widget.GlanceWidgetRedirects
import se.trackky.widget.GlanceWidgetUpdater
import se.trackky.widget.WidgetTapHandler
import timber.log.Timber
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
        container.sync.recheckPermission()
        container.removeOrphanIcons()
        container.mergeDuplicateTrackers()
        container.lockScreenNotifier.show()
        container.sync.scheduler.onAppStart(
            container.sync.prefs.state.value.settings.enabled,
            container.sync.prefs.state.value.settings.interval,
        )
    }
}

class AppContainer(
    app: Application,
    val clock: Clock = SystemClock,
    logs: LogSystem = LogSystem(LogSystem.logsDir(app), clock),
) {
    private val database: TrackkyDatabase = TrackkyDatabase.create(app)

    private val timeFormats: TimeFormatStore =
        SharedPrefsTimeFormatStore(app.getSharedPreferences(SharedPrefsTimeFormatStore.FILE, Context.MODE_PRIVATE))

    /** The one formatter for times shown to the user (widget, lock screen); the app screens get theirs from [displayServices]. */
    val timeFormatter: TimeFormatter = TimeFormatter.stored(app, timeFormats, clock)

    val lockScreenStore: LockScreenStore =
        SharedPrefsLockScreenStore(app.getSharedPreferences(SharedPrefsLockScreenStore.FILE, Context.MODE_PRIVATE))

    /** Keeps the lock-screen notification current. Reads data through the repository, which is created below. */
    val lockScreenNotifier: LockScreenNotifier =
        LockScreenNotifier(app, lazy { repository }, lockScreenStore, clock, timeFormatter)

    /** Redraws home-screen surfaces, Quick Settings tiles and the lock-screen buttons after any data change; sync reuses it by writing via [repository]. */
    val widgetUpdater: WidgetUpdater =
        CompositeUpdater(listOf(GlanceWidgetUpdater(app), TileUpdater(app), lockScreenNotifier))

    /** Sync (010) calls `syncLog.record(SyncRecord(...))` after every attempt; Diagnostics shows the last one. */
    val syncLog: SyncLog = SyncLog(FileLastSyncStore(File(logs.dir, "last_sync.properties")))

    /** Stable random id of this installation, for the sync API's device field and for diagnostics. */
    val deviceId: DeviceId = DeviceId(File(app.noBackupFilesDir, "device_id"))

    private val syncPrefs = SyncPrefs(app.getSharedPreferences(SyncPrefs.FILE, Context.MODE_PRIVATE))

    private val syncScheduler = SyncScheduler(lazy { WorkManager.getInstance(app) })

    /** Uploaded tracker icons: `filesDir/icons/<key>.png`. */
    val iconFiles: IconFiles = IconFiles.forContext(app)

    /** What the tracker editor uses to import a picked image. */
    val iconImports: IconImports = AndroidIconImports(app, iconFiles)

    /** Local writes (app, widget, tile) also ask for a sync; merged pulled rows use [widgetUpdater] only. */
    private val writeUpdater: WidgetUpdater =
        CompositeUpdater(listOf(widgetUpdater, SyncTrigger(syncPrefs, syncScheduler)))

    val repository: TrackkyRepository =
        TrackkyRepository(
            database.trackerDao(),
            database.eventDao(),
            clock,
            writeUpdater,
            iconFiles = iconFiles,
            currencyCode = { timeFormats.currency.value },
        )

    private val tileSlotStore: TileSlotStore = DataStoreTileSlotStore(app)

    /** Re-points widgets and tile slots from a merged-away duplicate tracker to the one that stays. */
    private val redirects: TrackerRedirects =
        CompositeRedirects(listOf(GlanceWidgetRedirects(app), TileSlotRedirects(tileSlotStore)))

    /**
     * Once at start: folds trackers that share a name into one (see [DuplicateMerger]); a no-op when none do.
     * When it merged, surfaces redraw and a sync is requested so the moves and tombstones reach the server.
     */
    fun mergeDuplicateTrackers() {
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                val merged = DuplicateMerger(database.syncDao(), clock, redirects).run()
                if (merged.isNotEmpty()) writeUpdater.refresh()
            } catch (e: Exception) {
                Timber.e(e, "duplicate tracker merge failed")
            }
        }
    }

    /** Deletes uploaded-icon files that no tracker uses; called once at start, off the main thread. */
    fun removeOrphanIcons() {
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch { repository.removeOrphanIcons(iconFiles) }
    }

    val sync: SyncServices =
        run {
            val tokens =
                EncryptedTokenStore(
                    File(EncryptedTokenStore.secretsDir(app), "api_token.bin"),
                    lazy { EncryptedTokenStore.keystoreAead(app) },
                )
            val pins = FilePinStore(File(EncryptedTokenStore.secretsDir(app), "pinned_certificate.der"))
            val apiFactory = DefaultApiFactory(clock, BuildConfig.VERSION_NAME, networkId = AndroidNetworkId(app))
            val localNetwork = AndroidLocalNetworkAccess(app)
            val engine =
                SyncEngine(
                    RoomSyncLocal(database.syncDao(), widgetUpdater, clock, redirects),
                    syncPrefs,
                    tokens,
                    pins,
                    apiFactory,
                    deviceId::get,
                    syncLog,
                    clock,
                    localNetwork,
                    iconFiles,
                )
            SyncServices(
                syncPrefs,
                tokens,
                pins,
                SyncRunner(engine, syncPrefs, localNetwork),
                syncScheduler,
                syncLog,
                TlsProbe(),
                apiFactory,
                clock,
                localNetwork,
            )
        }

    val widgetTapHandler: WidgetTapHandler = WidgetTapHandler(repository, clock)

    val lockScreenTapHandler: LockScreenTapHandler = LockScreenTapHandler(repository, lockScreenNotifier)

    private val notificationPermission = AndroidNotificationPermission(app)

    val lockScreenServices: LockScreenServices =
        LockScreenServices(lockScreenStore, notificationPermission) { lockScreenNotifier.show() }

    /** What the Display settings tab changes; a change redraws the widgets, tiles and lock-screen buttons. */
    val displayServices: DisplayServices =
        DisplayServices(timeFormats, { DateFormat.is24HourFormat(app) }) { widgetUpdater.refresh() }

    val tileSlots: TileSlotStore = tileSlotStore

    val tileActionHandler: TileActionHandler = TileActionHandler(repository, tileSlots, clock)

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
            timeFormat = { timeFormats.format.value.key },
            settingsLayout = { timeFormats.layout.value.key },
            currency = { timeFormats.currency.value },
            lockScreen = {
                LockScreenStatus(
                    lockScreenStore.settings.value.enabled,
                    lockScreenStore.settings.value.trackerIds.size,
                    notificationPermission.isGranted(),
                )
            },
        )
}
