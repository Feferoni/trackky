package se.trackky.sync

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import se.trackky.Clock
import se.trackky.diagnostics.SyncLog
import timber.log.Timber
import java.io.IOException
import java.util.UUID

sealed interface SaveResult {
    data object Saved : SaveResult

    data class Invalid(
        val problem: AddressProblem,
    ) : SaveResult
}

sealed interface ConnectionResult {
    data class Ok(
        val health: Health,
    ) : ConnectionResult

    /** First contact (or a re-pin): the user must confirm [candidate] before anything is trusted. */
    data class NeedsPin(
        val candidate: PinCandidate,
        /** Fingerprint of the certificate pinned so far, when this is a re-pin. */
        val previousFingerprint: String?,
    ) : ConnectionResult

    data class Failed(
        val kind: ErrorKind,
        val message: String,
        val requestId: String?,
        /** True for a TLS failure against a pinned server: the user may re-pin. */
        val canRepin: Boolean,
    ) : ConnectionResult

    data class Invalid(
        val problem: AddressProblem,
    ) : ConnectionResult

    /** Nothing was sent: the local network permission is missing. */
    data object PermissionDenied : ConnectionResult
}

/** The pieces behind the Settings screen and the scheduled work, wired once in the container. */
class SyncServices(
    val prefs: SyncPrefs,
    val tokens: TokenStore,
    val pins: PinStore,
    val runner: SyncRunner,
    val scheduler: SyncScheduler,
    val syncLog: SyncLog,
    private val chains: ChainFetcher,
    private val apiFactory: ApiFactory,
    val clock: Clock,
    val localNetwork: LocalNetworkAccess,
    private val newRequestId: () -> String = { UUID.randomUUID().toString() },
) {
    /**
     * Stores the settings. Any save lifts an auth/TLS block (the user changed something). Moving to a
     * different server (scheme, host or port) forgets the pin and the cursor. A non-blank [newToken]
     * replaces the stored token.
     */
    fun save(
        address: String,
        allowPlainHttp: Boolean,
        newToken: String?,
    ): SaveResult {
        val check = ServerAddress.parse(address, allowPlainHttp)
        if (check is AddressCheck.Invalid) return SaveResult.Invalid(check.problem)
        val old = prefs.state.value.settings
        val next = old.copy(address = address.trim(), allowPlainHttp = allowPlainHttp)
        if (origin(old) != origin(next)) {
            (check as AddressCheck.Valid).url.let {
                Timber.i(
                    "sync address changed: host=%s port=%d",
                    it.host,
                    it.port,
                )
            }
            pins.clear()
            prefs.resetForNewServer(next)
        } else {
            prefs.updateSettings(next)
            prefs.setBlocked(null)
        }
        if (!newToken.isNullOrBlank()) {
            tokens.set(newToken.trim())
            prefs.setBlocked(null)
        }
        scheduler.settingsChanged(next.enabled, next.interval)
        return SaveResult.Saved
    }

    fun setEnabled(enabled: Boolean) {
        prefs.updateSettings(
            prefs.state.value.settings
                .copy(enabled = enabled),
        )
        prefs.setBlocked(null)
        scheduler.settingsChanged(enabled, prefs.state.value.settings.interval)
    }

    fun setInterval(interval: SyncInterval) {
        val settings = prefs.state.value.settings
        if (settings.interval == interval) return
        prefs.updateSettings(settings.copy(interval = interval))
        Timber.i("sync interval changed: %s", interval.key)
        scheduler.intervalChanged(settings.enabled, interval)
    }

    /**
     * Process start and Settings resume: if the permission was granted since a sync was blocked on it,
     * lift the block and ask for a sync. Never prompts.
     */
    fun recheckPermission() {
        if (runner.liftPermissionBlock() && prefs.state.value.settings.enabled) scheduler.requestSync()
    }

    fun clearToken() {
        tokens.clear()
    }

    fun acceptPin(candidate: PinCandidate) {
        pins.set(candidate.certificate)
        prefs.setBlocked(null)
    }

    /** `GET /api/health` against the saved settings; fetches the certificate first when https is not pinned yet. */
    suspend fun testConnection(repin: Boolean = false): ConnectionResult {
        if (!localNetwork.isGranted()) return ConnectionResult.PermissionDenied
        val settings = prefs.state.value.settings
        val url =
            when (val check = ServerAddress.parse(settings.address, settings.allowPlainHttp)) {
                is AddressCheck.Valid -> check.url
                is AddressCheck.Invalid -> return ConnectionResult.Invalid(check.problem)
            }
        val pin = pins.get()
        if (url.isHttps && (pin == null || repin)) {
            return try {
                val chain = withContext(Dispatchers.IO) { chains.fetch(url.host, url.port) }
                ConnectionResult.NeedsPin(TlsProbe.candidate(chain), pin?.let(Fingerprint::of))
            } catch (e: IOException) {
                val kind = if (e is javax.net.ssl.SSLException) ErrorKind.TLS else ErrorKind.NETWORK
                ConnectionResult.Failed(kind, e.message ?: e.javaClass.simpleName, null, canRepin = false)
            }
        }
        val requestId = newRequestId()
        return try {
            val api = apiFactory.create(url, pin) { prefs.state.value.settings.allowPlainHttp }
            ConnectionResult.Ok(api.health(requestId))
        } catch (e: ApiFailure) {
            ConnectionResult.Failed(
                e.kind,
                e.message.orEmpty(),
                e.requestId,
                canRepin =
                    e.kind == ErrorKind.TLS && pin != null,
            )
        }
    }

    private fun origin(s: SyncSettings): Triple<String, String, Int>? =
        (ServerAddress.parse(s.address, true) as? AddressCheck.Valid)?.url?.let(::originOf)

    private fun originOf(url: HttpUrl) = Triple(url.scheme, url.host, url.port)
}
