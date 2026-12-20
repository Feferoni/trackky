package se.trackky.sync

import kotlinx.coroutines.CancellationException
import se.trackky.Clock
import se.trackky.SystemClock
import se.trackky.data.DuplicateMerger
import se.trackky.data.Event
import se.trackky.data.MergeResult
import se.trackky.data.SyncDao
import se.trackky.data.Tracker
import se.trackky.data.TrackerRedirects
import se.trackky.data.WidgetUpdater
import se.trackky.data.WipedTracker
import se.trackky.diagnostics.SyncLog
import se.trackky.diagnostics.SyncOutcome
import se.trackky.diagnostics.SyncRecord
import se.trackky.icons.CustomIcons
import se.trackky.icons.IconFiles
import timber.log.Timber
import java.util.UUID

/** What sync needs from the local database. */
interface SyncLocal {
    suspend fun trackers(): List<Tracker>

    suspend fun unsyncedEvents(): List<Event>

    suspend fun markPushed(events: List<Event>)

    /** Drops the acknowledged local tracker tombstones and their events; returns what was wiped. */
    suspend fun purgeTombstones(trackerIds: Collection<String>): List<WipedTracker>

    suspend fun merge(
        trackers: List<Tracker>,
        events: List<Event>,
    ): MergeResult

    /**
     * Folds trackers that share a name into one (task 040) and returns how many duplicates were merged.
     * [requestId] is the sync request that brought the clash in; it only goes to the log.
     */
    suspend fun mergeDuplicateNames(requestId: String?): Int = 0

    /** Called when an icon file arrived, so widget and tiles can redraw their fallback icons. */
    suspend fun iconsChanged() = Unit
}

/**
 * Room-backed [SyncLocal]. A merge that changed rows refreshes the widget and the tiles through the same
 * [WidgetUpdater] the repository uses for local writes, once per merge, and not at all when nothing changed.
 * The updater passed here must not trigger another sync (pulled data is already synced).
 */
class RoomSyncLocal(
    private val dao: SyncDao,
    private val surfaces: WidgetUpdater,
    clock: Clock = SystemClock,
    redirects: TrackerRedirects = TrackerRedirects.None,
) : SyncLocal {
    private val merger = DuplicateMerger(dao, clock, redirects)

    override suspend fun trackers() = dao.allTrackers()

    override suspend fun unsyncedEvents() = dao.unsyncedEvents()

    override suspend fun markPushed(events: List<Event>) = dao.markPushed(events)

    override suspend fun purgeTombstones(trackerIds: Collection<String>): List<WipedTracker> {
        val purged = dao.purgeTombstones(trackerIds)
        for (w in purged) Timber.i("sync: tombstone acknowledged, purged tracker=%s events=%d", w.id, w.events)
        return purged
    }

    override suspend fun iconsChanged() = surfaces.refresh()

    override suspend fun mergeDuplicateNames(requestId: String?): Int {
        val merged = merger.run(requestId)
        if (merged.isNotEmpty()) surfaces.refresh()
        return merged.size
    }

    override suspend fun merge(
        trackers: List<Tracker>,
        events: List<Event>,
    ): MergeResult {
        val result = dao.merge(trackers, events)
        if (result.eventsSkipped >
            0
        ) {
            Timber.w("sync: skipped %d pulled events with unknown tracker", result.eventsSkipped)
        }
        for (w in result.wiped) Timber.i("sync: tombstone received, wiped tracker=%s events=%d", w.id, w.events)
        if (result.changed) surfaces.refresh()
        return result
    }
}

sealed interface SyncResult {
    data class Success(
        val pushedEvents: Int,
        val pulledEvents: Int,
        val pulledTrackers: Int,
    ) : SyncResult

    data class Failure(
        val kind: ErrorKind,
        val detail: String,
        val message: String,
        val httpStatus: Int? = null,
    ) : SyncResult
}

/**
 * One sync attempt: push unsynced events (batches of at most [BATCH]) and all trackers, mark what the server
 * accepted, merge what it returned, follow `has_more`, then log exactly one [SyncRecord].
 */
class SyncEngine(
    private val local: SyncLocal,
    private val prefs: SyncPrefs,
    private val tokens: TokenStore,
    private val pins: PinStore,
    private val apiFactory: ApiFactory,
    private val deviceId: () -> String,
    private val syncLog: SyncLog,
    private val clock: Clock,
    private val localNetwork: LocalNetworkAccess,
    private val iconFiles: IconFiles? = null,
    private val newRequestId: () -> String = { UUID.randomUUID().toString() },
) {
    suspend fun run(): SyncResult {
        val started = clock.now()
        var lastRequestId: String? = null
        var pushed = 0
        var pulledEvents = 0
        var pulledTrackers = 0
        val result: SyncResult =
            try {
                val api = prepare()
                val token = checkNotNull(tokens.get())
                var passes = 0
                do {
                    passes++
                    val plan = plan(local.trackers(), local.unsyncedEvents())
                    var index = 0
                    var hasMore = false
                    var requests = 0
                    while (index < plan.size || hasMore) {
                        check(requests++ < MAX_REQUESTS) { "too many requests in one sync" }
                        val (trackers, events) = plan.getOrElse(index) { emptyList<Tracker>() to emptyList() }
                        index++
                        val requestId = newRequestId().also { lastRequestId = it }
                        val response =
                            api.sync(
                                token,
                                requestId,
                                SyncRequest(
                                    deviceId = deviceId(),
                                    trackers = trackers.map(Wire::toWire),
                                    events = events.map(Wire::toWire),
                                    since = prefs.state.value.cursor,
                                ),
                            )
                        val accepted = response.acceptedEventIds.toSet()
                        val acceptedTrackers = response.acceptedTrackerIds.toSet()
                        val tombstones = trackers.filter { it.deleted }
                        for (t in tombstones) Timber.i("sync: pushing tombstone tracker=%s", t.id)
                        val sent = events.filter { it.id in accepted }
                        Timber.i(
                            "sync: request=%s events pushed=%d with_cost=%d pulled=%d with_cost=%d",
                            requestId,
                            sent.size,
                            sent.count { it.costMicros != null },
                            response.changes.events.size,
                            response.changes.events.count { it.costMicros != null },
                        )
                        local.markPushed(sent)
                        local.purgeTombstones(tombstones.map { it.id }.filter { it in acceptedTrackers })
                        pushed += sent.size
                        val merge =
                            local.merge(
                                response.changes.trackers.map(Wire::toLocal),
                                response.changes.events.map(Wire::toLocal),
                            )
                        pulledEvents += merge.eventsChanged
                        pulledTrackers += merge.trackersChanged
                        prefs.setCursor(response.cursor)
                        hasMore = response.hasMore
                    }
                    // Names that clash after the pull are merged; the moved events and the tombstones go out
                    // in the next pass. Events written while this pass ran get one more pass too (bounded).
                    val merged = local.mergeDuplicateNames(lastRequestId) > 0
                } while (passes < MAX_PASSES && (merged || local.unsyncedEvents().isNotEmpty()))
                syncIcons(api, token)
                recordVia(api, lastRequestId)
                SyncResult.Success(pushed, pulledEvents, pulledTrackers)
            } catch (e: ApiFailure) {
                lastRequestId = e.requestId ?: lastRequestId
                SyncResult.Failure(e.kind, e.detail, e.message.orEmpty(), e.httpStatus)
            } catch (e: MalformedResponseException) {
                SyncResult.Failure(ErrorKind.SERVER, "malformed_response", e.message.orEmpty())
            } catch (e: CancellationException) {
                throw e
            } catch (e: IllegalStateException) {
                SyncResult.Failure(ErrorKind.SERVER, "sync_aborted", e.message.orEmpty())
            }
        finish(started, lastRequestId, result, pushed, pulledEvents, pulledTrackers)
        return result
    }

    /** Remembers and logs (host only) which address the sync went through; nothing when there is only one. */
    private fun recordVia(
        api: SyncApi,
        requestId: String?,
    ) {
        val via = api.usedVia ?: return
        prefs.setLastVia(via)
        Timber.i("sync: request=%s via=%s host=%s", requestId, via.wireName, api.usedHost)
    }

    /** Uploads missing icons and fetches the ones live trackers reference; never fails the sync. */
    private suspend fun syncIcons(
        api: SyncApi,
        token: String,
    ) {
        val files = iconFiles ?: return
        val keys = local.trackers().filter { !it.deleted }.map { it.icon }
        if (keys.none(CustomIcons::isCustomKey)) return
        val result = IconSync(files).run(api, token, keys, newRequestId)
        if (result.downloaded > 0) local.iconsChanged()
    }

    private fun finish(
        started: java.time.Instant,
        requestId: String?,
        result: SyncResult,
        pushed: Int,
        pulledEvents: Int,
        pulledTrackers: Int,
    ) {
        val now = clock.now()
        val duration = now.toEpochMilli() - started.toEpochMilli()
        when (result) {
            is SyncResult.Success -> {
                prefs.setLastSuccess(now.toEpochMilli())
                prefs.setBlocked(null)
                syncLog.record(
                    SyncRecord(
                        now,
                        requestId,
                        SyncOutcome.SUCCESS,
                        null,
                        null,
                        pushed,
                        pulledEvents,
                        pulledTrackers,
                        duration,
                    ),
                )
            }

            is SyncResult.Failure -> {
                if (result.kind.blocksUntilSettingsChange) prefs.setBlocked(result.kind.wireName)
                val outcome =
                    when (result.kind) {
                        ErrorKind.NETWORK -> SyncOutcome.OFFLINE
                        ErrorKind.AUTH -> SyncOutcome.UNAUTHORIZED
                        ErrorKind.BAD_REQUEST -> SyncOutcome.REJECTED
                        ErrorKind.SERVER -> SyncOutcome.SERVER_ERROR
                        ErrorKind.PERMISSION -> SyncOutcome.PERMISSION_DENIED
                        ErrorKind.TLS, ErrorKind.CONFIG -> SyncOutcome.ERROR
                    }
                syncLog.record(
                    SyncRecord(
                        now,
                        requestId,
                        outcome,
                        errorClass = "${result.kind.wireName}:${result.detail}",
                        httpStatus = result.httpStatus,
                        pushedEvents = pushed,
                        pulledEvents = pulledEvents,
                        pulledTrackers = pulledTrackers,
                        durationMs = duration,
                        message = result.message,
                    ),
                )
            }
        }
    }

    /** Validates the configuration and builds the client, or throws a `config`/`tls` [ApiFailure]. */
    private fun prepare(): SyncApi {
        if (!localNetwork.isGranted()) throw ApiFailure(ErrorKind.PERMISSION, DENIED, DENIED_MESSAGE)
        val settings = prefs.state.value.settings
        val url =
            when (val check = ServerAddress.parse(settings.address, settings.allowPlainHttp)) {
                is AddressCheck.Valid -> check.url

                is AddressCheck.Invalid -> throw ApiFailure(
                    ErrorKind.CONFIG,
                    check.problem.name.lowercase(),
                    "server address: ${check.problem}",
                )
            }
        val remote =
            settings.remoteAddress.takeIf { it.isNotBlank() }?.let {
                when (val r = ServerAddress.parseRemote(it)) {
                    is AddressCheck.Valid -> r.url

                    is AddressCheck.Invalid -> throw ApiFailure(
                        ErrorKind.CONFIG,
                        r.problem.name.lowercase(),
                        "remote address: ${r.problem}",
                    )
                }
            }
        if (tokens.get().isNullOrEmpty()) throw ApiFailure(ErrorKind.CONFIG, "no_token", "no API token is set")
        val pin = pins.get()
        if (url.isHttps &&
            pin == null
        ) {
            throw ApiFailure(ErrorKind.TLS, "not_pinned", "the server certificate has not been confirmed yet")
        }
        if (url.isHttps && pins.status() == PinStatus.OUTDATED) {
            throw ApiFailure(
                ErrorKind.TLS,
                "pin_outdated",
                "the pinned certificate is an intermediate that Caddy rotates; re-pin in Settings (root CA)",
            )
        }
        return apiFactory.createRouted(url, remote, pin) { prefs.state.value.settings.allowPlainHttp }
    }

    companion object {
        const val BATCH = 500
        const val DENIED = "local_network_denied"
        const val DENIED_MESSAGE =
            "Local network permission is not granted, so nothing was sent. Allow it in the app's settings."
        private const val MAX_REQUESTS = 100
        private const val MAX_PASSES = 3

        /** Requests to send: tracker chunks first (so events find their tracker), then event chunks. */
        fun plan(
            trackers: List<Tracker>,
            events: List<Event>,
        ): List<Pair<List<Tracker>, List<Event>>> {
            val tChunks = trackers.chunked(BATCH).ifEmpty { listOf(emptyList()) }
            val eChunks = events.chunked(BATCH)
            return tChunks.dropLast(1).map { it to emptyList<Event>() } +
                (tChunks.last() to eChunks.firstOrNull().orEmpty()) +
                eChunks.drop(1).map { emptyList<Tracker>() to it }
        }
    }
}
