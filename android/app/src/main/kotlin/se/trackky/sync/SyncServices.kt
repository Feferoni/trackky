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

    /** The remote address is not acceptable (not https, a path, a bad port, ...). Nothing was saved. */
    data class InvalidRemote(
        val problem: AddressProblem,
    ) : SaveResult
}

sealed interface ConnectionResult {
    data class Ok(
        val health: Health,
        /** The address that answered; null when there is only a home address. */
        val via: Via? = null,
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

/** Outcome of [SyncServices.applySetup]. Nothing is saved unless it is [Applied]. */
sealed interface SetupResult {
    /** Address, token and (for https) the root pin are saved and sync is switched on. */
    data class Applied(
        val fingerprint: String?,
    ) : SetupResult

    data class Invalid(
        val problem: AddressProblem,
    ) : SetupResult

    /** The root CA the server serves is not the one the link names. Both are public values. */
    data class CaMismatch(
        val expected: String,
        val actual: String,
    ) : SetupResult

    data class Failed(
        val kind: ErrorKind,
        val message: String,
    ) : SetupResult

    /** Nothing was sent: the local network permission is missing. */
    data object PermissionDenied : SetupResult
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
     * replaces the stored token. [remoteAddress] is the optional second address (https only, blank for none);
     * it is under the same root CA, so changing it never touches the pin.
     */
    fun save(
        address: String,
        allowPlainHttp: Boolean,
        newToken: String?,
        remoteAddress: String = prefs.state.value.settings.remoteAddress,
    ): SaveResult {
        val check = ServerAddress.parse(address, allowPlainHttp)
        if (check is AddressCheck.Invalid) return SaveResult.Invalid(check.problem)
        if (remoteAddress.isNotBlank()) {
            (ServerAddress.parseRemote(remoteAddress) as? AddressCheck.Invalid)?.let {
                return SaveResult.InvalidRemote(it.problem)
            }
        }
        val old = prefs.state.value.settings
        val next =
            old.copy(
                address = address.trim(),
                allowPlainHttp = allowPlainHttp,
                remoteAddress = remoteAddress.trim(),
            )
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
        pins.set(candidate.certificate, fallback = !candidate.isRoot)
        Timber.i(
            "pinned %s: fingerprint=%s",
            if (candidate.isRoot) "root CA" else "fallback certificate",
            candidate.fingerprint,
        )
        prefs.setBlocked(null)
    }

    /**
     * Applies a confirmed setup link (QR code or deep link). For https the root CA is fetched from
     * [ROOT_PATH], must be a valid root for the chain the server presents, and its SHA-256 must equal the
     * link's `ca`; only then are the address, the token and the pin saved (address first: it forgets the old
     * pin when the server changes) and sync switched on. A mismatch or any failure saves nothing.
     * The caller has asked for the local network permission; without it nothing is sent.
     */
    suspend fun applySetup(link: SetupLink): SetupResult {
        if (!localNetwork.isGranted()) return SetupResult.PermissionDenied
        val allowPlainHttp = prefs.state.value.settings.allowPlainHttp
        (ServerAddress.parse(link.address, allowPlainHttp) as? AddressCheck.Invalid)?.let {
            return SetupResult.Invalid(it.problem)
        }
        var root: java.security.cert.X509Certificate? = null
        if (link.isHttps) {
            val expected = link.ca ?: return SetupResult.Invalid(AddressProblem.NOT_A_URL)
            when (val checked = fetchRootFor(link, expected)) {
                is Fetched.Root -> root = checked.cert
                is Fetched.Rejected -> return checked.result
            }
        }
        // The link describes the whole setup: a link without `remote` clears an old remote address.
        save(link.address, allowPlainHttp, link.token, link.remoteAddress.orEmpty())
        root?.let { pins.set(it, fallback = false) }
        prefs.setBlocked(null)
        setEnabled(true)
        Timber.i(
            "setup applied: host=%s port=%d pinned=%s remote=%s",
            link.host,
            link.port,
            root != null,
            link.remoteHost,
        )
        return SetupResult.Applied(root?.let(Fingerprint::of))
    }

    private sealed interface Fetched {
        class Root(
            val cert: java.security.cert.X509Certificate,
        ) : Fetched

        class Rejected(
            val result: SetupResult,
        ) : Fetched
    }

    private suspend fun fetchRootFor(
        link: SetupLink,
        expected: String,
    ): Fetched {
        fun reject(
            kind: ErrorKind,
            message: String,
        ) = Fetched.Rejected(SetupResult.Failed(kind, message))
        return try {
            val found = withContext(Dispatchers.IO) { chains.discover(link.host, link.port) }
            val root = found.root ?: return reject(ErrorKind.TLS, "the server does not offer its root CA at $ROOT_PATH")
            rootProblem(root, found.chain)?.let { return reject(ErrorKind.TLS, it) }
            val actual = Fingerprint.of(root)
            if (actual.replace(":", "").lowercase() != expected.replace(":", "").lowercase()) {
                Timber.w("setup refused: root CA of %s:%d does not match the link", link.host, link.port)
                return Fetched.Rejected(SetupResult.CaMismatch(link.caDisplay.orEmpty(), actual))
            }
            Fetched.Root(root)
        } catch (e: RootTooLargeException) {
            reject(ErrorKind.TLS, e.message.orEmpty())
        } catch (e: IOException) {
            val kind = if (e is javax.net.ssl.SSLException) ErrorKind.TLS else ErrorKind.NETWORK
            reject(kind, e.message ?: e.javaClass.simpleName)
        }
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
        // An outdated pin (the old intermediate) is never used: the user re-pins first.
        if (url.isHttps && (pin == null || repin || pins.status() == PinStatus.OUTDATED)) {
            return discoverPin(url, pin)
        }
        val remote = settings.remoteAddress.takeIf { it.isNotBlank() }?.let { ServerAddress.parseRemote(it) }
        if (remote is AddressCheck.Invalid) return ConnectionResult.Invalid(remote.problem)
        val requestId = newRequestId()
        return try {
            val api =
                apiFactory.createRouted(url, (remote as? AddressCheck.Valid)?.url, pin) {
                    prefs.state.value.settings.allowPlainHttp
                }
            val health = api.health(requestId)
            ConnectionResult.Ok(health, api.usedVia)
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

    /** First contact or re-pin: find the root CA to offer, verified against the chain the server presents. */
    private suspend fun discoverPin(
        url: HttpUrl,
        previous: java.security.cert.X509Certificate?,
    ): ConnectionResult =
        try {
            val found = withContext(Dispatchers.IO) { chains.discover(url.host, url.port) }
            val previousFingerprint = previous?.let(Fingerprint::of)
            val root = found.root
            if (root == null) {
                Timber.w("server offers no root CA at %s; falling back to the top of the presented chain", ROOT_PATH)
                ConnectionResult.NeedsPin(TlsProbe.candidate(found.chain), previousFingerprint)
            } else {
                rootProblem(root, found.chain)?.let { problem ->
                    Timber.w("refusing the offered root CA: %s", problem)
                    return ConnectionResult.Failed(ErrorKind.TLS, problem, null, canRepin = false)
                }
                ConnectionResult.NeedsPin(PinCandidate(root, Fingerprint.of(root), isRoot = true), previousFingerprint)
            }
        } catch (e: RootTooLargeException) {
            ConnectionResult.Failed(ErrorKind.TLS, e.message.orEmpty(), null, canRepin = false)
        } catch (e: IOException) {
            val kind = if (e is javax.net.ssl.SSLException) ErrorKind.TLS else ErrorKind.NETWORK
            ConnectionResult.Failed(kind, e.message ?: e.javaClass.simpleName, null, canRepin = false)
        }

    /** Null when [root] is a self-signed, currently valid root that signs [chain]; else why not. */
    private fun rootProblem(
        root: java.security.cert.X509Certificate,
        chain: List<java.security.cert.X509Certificate>,
    ): String? {
        if (!TlsProbe.isSelfSigned(root)) return "the certificate offered at $ROOT_PATH is not a self-signed root"
        return try {
            PinnedTrustManager(root, clock).checkServerTrusted(chain.toTypedArray(), "UNKNOWN")
            null
        } catch (e: java.security.cert.CertificateException) {
            "the certificate offered at $ROOT_PATH does not sign the chain the server presented: ${e.message}"
        }
    }

    private fun origin(s: SyncSettings): Triple<String, String, Int>? =
        (ServerAddress.parse(s.address, true) as? AddressCheck.Valid)?.url?.let(::originOf)

    private fun originOf(url: HttpUrl) = Triple(url.scheme, url.host, url.port)
}
