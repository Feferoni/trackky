package se.trackky.ui.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import se.trackky.diagnostics.SyncOutcome
import se.trackky.display.TimeFormatter
import se.trackky.sync.AddressCheck
import se.trackky.sync.AddressParts
import se.trackky.sync.AddressProblem
import se.trackky.sync.ConnectionResult
import se.trackky.sync.ErrorKind
import se.trackky.sync.Fingerprint
import se.trackky.sync.PinCandidate
import se.trackky.sync.PinStatus
import se.trackky.sync.RunOutcome
import se.trackky.sync.SaveResult
import se.trackky.sync.ServerAddress
import se.trackky.sync.SyncInterval
import se.trackky.sync.SyncResult
import se.trackky.sync.SyncServices
import se.trackky.sync.Via
import se.trackky.sync.status
import java.time.Instant

/** Result of the last button press, shown under the buttons. Never contains the token. */
sealed interface Notice {
    data object Saved : Notice

    /** The remote address field is not acceptable; nothing was saved. */
    data class RemoteInvalid(
        val problem: AddressProblem,
    ) : Notice

    data class AddressInvalid(
        val problem: AddressProblem,
    ) : Notice

    data class ConnectionOk(
        val version: String,
    ) : Notice

    data class ConnectionFailed(
        val kind: ErrorKind,
        val message: String,
        val requestId: String?,
        val canRepin: Boolean,
    ) : Notice

    data object SyncOk : Notice

    data class SyncFailed(
        val kind: ErrorKind,
        val message: String,
    ) : Notice

    data object SyncOff : Notice
}

/** The certificate the user is asked to confirm. */
data class PinPrompt(
    val candidate: PinCandidate,
    val previousFingerprint: String?,
) {
    val fingerprint: String get() = candidate.fingerprint
    val isRoot: Boolean get() = candidate.isRoot

    /** Expiry date of the certificate to pin, `yyyy-MM-dd` in UTC. */
    val expires: String get() = candidate.expiry.toString().take(DATE_CHARS)

    private companion object {
        const val DATE_CHARS = 10
    }
}

data class LastError(
    val errorClass: String,
    val message: String?,
    val requestId: String?,
    val at: String,
)

/** Deliberately without the token: it lives only in [SettingsViewModel.tokenDraft] and the encrypted store. */
data class SettingsState(
    /** The address as one string (what gets saved), composed from [scheme], [host] and [port]. */
    val address: String = "",
    val scheme: String = "https",
    val host: String = "",
    /** Empty means the scheme's default (443 for https, 80 for http). */
    val port: String = "",
    val interval: SyncInterval = SyncInterval.DEFAULT,
    val allowPlainHttp: Boolean = false,
    val enabled: Boolean = false,
    val addressProblem: AddressProblem? = null,
    /** The optional remote (Tailscale) address: host and port, always https. */
    val remoteHost: String = "",
    val remotePort: String = "",
    val remoteProblem: AddressProblem? = null,
    /** The address the last successful sync went through. */
    val lastVia: Via? = null,
    val tokenSet: Boolean = false,
    val pinnedFingerprint: String? = null,
    /** [PinStatus.OUTDATED] is the pin of an older version: the tab explains and offers re-pin. */
    val pinStatus: PinStatus = PinStatus.NONE,
    val lastSuccess: String? = null,
    val lastError: LastError? = null,
    val blocked: Boolean = false,
    val busy: Boolean = false,
    val notice: Notice? = null,
    val pinPrompt: PinPrompt? = null,
    /** One-shot: the screen should launch the system permission dialog, then call [SettingsViewModel.onPermissionRequestLaunched]. */
    val permissionRequest: Boolean = false,
    /** The user refused (or revoked) local network access: show why it is needed and how to grant it. */
    val permissionDenied: Boolean = false,
)

class SettingsViewModel(
    private val sync: SyncServices,
    private val timeFormatter: TimeFormatter,
) : ViewModel() {
    private val saved = sync.prefs.state.value.settings
    private val draft =
        MutableStateFlow(
            Draft(ServerAddress.split(saved.address), saved.allowPlainHttp, remoteParts(saved.remoteAddress)),
        )
    private val ui =
        MutableStateFlow(
            Ui(tokenSet = sync.tokens.isSet(), pinned = pinnedFingerprint(), pinStatus = sync.pins.status()),
        )
    private val token = MutableStateFlow("")
    private var knownAddress = saved.address
    private var knownPlain = saved.allowPlainHttp
    private var knownRemote = saved.remoteAddress

    /** The token being typed. Kept apart from [state] so it never ends up in a logged or saved state object. */
    val tokenDraft: StateFlow<String> = token.asStateFlow()

    val state: StateFlow<SettingsState> =
        combine(draft, ui, sync.prefs.state, sync.syncLog.last) { d, u, prefs, last ->
            SettingsState(
                address = ServerAddress.build(d.parts),
                scheme = d.parts.scheme,
                host = d.parts.host,
                port = d.parts.port,
                interval = prefs.settings.interval,
                allowPlainHttp = d.allowPlainHttp,
                enabled = prefs.settings.enabled,
                addressProblem = problemOf(d),
                remoteHost = d.remote.host,
                remotePort = d.remote.port,
                remoteProblem = remoteProblemOf(d),
                lastVia = prefs.lastVia,
                tokenSet = u.tokenSet,
                pinnedFingerprint = u.pinned,
                pinStatus = u.pinStatus,
                lastSuccess = prefs.lastSuccessEpochMs?.let { format(Instant.ofEpochMilli(it)) },
                lastError =
                    last?.takeIf { it.outcome != SyncOutcome.SUCCESS }?.let {
                        LastError(it.errorClass.orEmpty(), it.message, it.requestId, format(it.at))
                    },
                blocked = prefs.blockedReason != null,
                busy = u.busy,
                notice = u.notice,
                pinPrompt = u.pinPrompt,
                permissionRequest = u.permissionRequest,
                permissionDenied = u.permissionDenied,
            )
        }.stateIn(viewModelScope, kotlinx.coroutines.flow.SharingStarted.Eagerly, SettingsState())

    /** A whole address (pasted, or set by QR setup): split into scheme, host and port. */
    fun onAddress(text: String) = draft.update { it.copy(parts = ServerAddress.split(text)) }

    /** The host field. A pasted `https://host:port` or `host:port` is split over the three fields. */
    fun onHost(text: String) =
        draft.update {
            if ("://" in text || HOST_PORT.matches(text.trim())) {
                it.copy(parts = ServerAddress.split(text))
            } else {
                it.copy(parts = it.parts.copy(host = text))
            }
        }

    fun onPort(text: String) =
        draft.update {
            it.copy(parts = it.parts.copy(port = text.filter { c -> c.isDigit() }.take(MAX_PORT_DIGITS)))
        }

    /** The remote host field. A pasted `https://host:port` or `host:port` is split over the two fields. */
    fun onRemoteHost(text: String) =
        draft.update {
            if ("://" in text || HOST_PORT.matches(text.trim())) {
                it.copy(remote = ServerAddress.split(text).copy(scheme = "https"))
            } else {
                it.copy(remote = it.remote.copy(host = text))
            }
        }

    fun onRemotePort(text: String) =
        draft.update {
            it.copy(remote = it.remote.copy(port = text.filter { c -> c.isDigit() }.take(MAX_PORT_DIGITS)))
        }

    fun onScheme(scheme: String) = draft.update { it.copy(parts = it.parts.copy(scheme = scheme)) }

    /** Switching plain HTTP off puts the scheme back to https. */
    fun onAllowPlainHttp(on: Boolean) =
        draft.update {
            val parts = if (!on && it.parts.scheme == "http") it.parts.copy(scheme = "https") else it.parts
            it.copy(allowPlainHttp = on, parts = parts)
        }

    /** Applied at once (not part of Save): reschedules the periodic work. */
    fun onInterval(interval: SyncInterval) = sync.setInterval(interval)

    fun onToken(text: String) {
        token.value = text
    }

    fun onEnabled(on: Boolean) {
        if (on) guarded(Pending.ENABLE) { sync.setEnabled(true) } else sync.setEnabled(false)
    }

    fun clearToken() {
        sync.clearToken()
        token.value = ""
        ui.update { it.copy(tokenSet = false) }
    }

    fun save() {
        saveInternal()
    }

    private fun saveInternal(): Boolean {
        val d = draft.value
        (ServerAddress.check(d.parts, d.allowPlainHttp) as? AddressCheck.Invalid)?.let { invalid ->
            ui.update { it.copy(notice = Notice.AddressInvalid(invalid.problem)) }
            return false
        }
        (remoteProblemOf(d))?.let { problem ->
            ui.update { it.copy(notice = Notice.RemoteInvalid(problem)) }
            return false
        }
        return when (
            val r =
                sync.save(
                    ServerAddress.build(d.parts),
                    d.allowPlainHttp,
                    token.value,
                    ServerAddress.build(d.remote),
                )
        ) {
            SaveResult.Saved -> {
                knownAddress = sync.prefs.state.value.settings.address
                knownPlain = sync.prefs.state.value.settings.allowPlainHttp
                knownRemote = sync.prefs.state.value.settings.remoteAddress
                token.value = ""
                ui.update {
                    it.copy(
                        tokenSet = sync.tokens.isSet(),
                        pinned = pinnedFingerprint(),
                        pinStatus = sync.pins.status(),
                        notice = Notice.Saved,
                    )
                }
                true
            }

            is SaveResult.Invalid -> {
                ui.update { it.copy(notice = Notice.AddressInvalid(r.problem)) }
                false
            }

            is SaveResult.InvalidRemote -> {
                ui.update { it.copy(notice = Notice.RemoteInvalid(r.problem)) }
                false
            }
        }
    }

    fun testConnection() = guarded(Pending.TEST) { test(repin = false) }

    fun repin() = guarded(Pending.REPIN) { test(repin = true) }

    /** Runs [action] when local network access is granted, else asks for it and runs [action] if the user agrees. */
    private fun guarded(
        pending: Pending,
        action: () -> Unit,
    ) {
        if (sync.localNetwork.isGranted()) {
            ui.update { it.copy(pending = null, permissionDenied = false) }
            action()
        } else {
            ui.update { it.copy(pending = pending, permissionRequest = true) }
        }
    }

    fun onPermissionRequestLaunched() = ui.update { it.copy(permissionRequest = false) }

    /** The system dialog came back; [granted] is the user's answer. */
    fun onPermissionResult(granted: Boolean) {
        val pending = ui.value.pending
        ui.update { it.copy(pending = null, permissionDenied = !granted) }
        if (!granted) return
        sync.recheckPermission()
        when (pending) {
            Pending.TEST -> test(repin = false)
            Pending.REPIN -> test(repin = true)
            Pending.SYNC -> runSyncNow()
            Pending.ENABLE -> sync.setEnabled(true)
            null -> Unit
        }
    }

    /** Settings came back to the foreground: the user may have granted access in the system settings. */
    fun onResume() {
        refreshFromStore()
        if (!sync.localNetwork.isGranted()) return
        sync.recheckPermission()
        ui.update { it.copy(permissionDenied = false) }
    }

    /** A setup (QR or link) may have changed the saved settings while this screen was away: show them. */
    private fun refreshFromStore() {
        val now = sync.prefs.state.value.settings
        if (now.address != knownAddress || now.allowPlainHttp != knownPlain || now.remoteAddress != knownRemote) {
            knownAddress = now.address
            knownPlain = now.allowPlainHttp
            knownRemote = now.remoteAddress
            draft.value = Draft(ServerAddress.split(now.address), now.allowPlainHttp, remoteParts(now.remoteAddress))
        }
        ui.update {
            it.copy(
                tokenSet = sync.tokens.isSet(),
                pinned = pinnedFingerprint(),
                pinStatus = sync.pins.status(),
            )
        }
    }

    private fun test(repin: Boolean) {
        if (ui.value.busy || !saveInternal()) return
        ui.update { it.copy(busy = true, notice = null) }
        viewModelScope.launch {
            val result = sync.testConnection(repin)
            ui.update {
                when (result) {
                    is ConnectionResult.Ok -> {
                        it.copy(busy = false, notice = Notice.ConnectionOk(result.health.version))
                    }

                    is ConnectionResult.NeedsPin -> {
                        it.copy(busy = false, pinPrompt = PinPrompt(result.candidate, result.previousFingerprint))
                    }

                    is ConnectionResult.Failed -> {
                        it.copy(
                            busy = false,
                            notice =
                                Notice.ConnectionFailed(
                                    result.kind,
                                    result.message,
                                    result.requestId,
                                    result.canRepin,
                                ),
                        )
                    }

                    is ConnectionResult.Invalid -> {
                        it.copy(busy = false, notice = Notice.AddressInvalid(result.problem))
                    }

                    ConnectionResult.PermissionDenied -> {
                        it.copy(busy = false, permissionDenied = true)
                    }
                }
            }
        }
    }

    /** The user compared the fingerprint and accepted it: trust it from now on, then test again. */
    fun acceptPin() {
        val prompt = ui.value.pinPrompt ?: return
        sync.acceptPin(prompt.candidate)
        ui.update { it.copy(pinPrompt = null, pinned = pinnedFingerprint(), pinStatus = sync.pins.status()) }
        test(repin = false)
    }

    fun dismissPin() = ui.update { it.copy(pinPrompt = null) }

    fun syncNow() {
        if (ui.value.busy) return
        guarded(Pending.SYNC) { runSyncNow() }
    }

    private fun runSyncNow() {
        if (ui.value.busy) return
        ui.update { it.copy(busy = true, notice = null) }
        viewModelScope.launch {
            val notice =
                when (val outcome = sync.runner.runManual()) {
                    is RunOutcome.Skipped -> {
                        Notice.SyncOff
                    }

                    is RunOutcome.Done -> {
                        when (val r = outcome.result) {
                            is SyncResult.Success -> Notice.SyncOk
                            is SyncResult.Failure -> Notice.SyncFailed(r.kind, r.message)
                        }
                    }
                }
            ui.update { it.copy(busy = false, notice = notice) }
        }
    }

    private fun pinnedFingerprint(): String? = sync.pins.get()?.let(Fingerprint::of)

    private fun problemOf(d: Draft): AddressProblem? =
        if (d.parts.host.isBlank() && d.parts.port.isBlank()) {
            null
        } else {
            (ServerAddress.check(d.parts, d.allowPlainHttp) as? AddressCheck.Invalid)?.problem
        }

    /** Null while the remote fields are empty (the address is optional). */
    private fun remoteProblemOf(d: Draft): AddressProblem? =
        if (d.remote.host.isBlank() && d.remote.port.isBlank()) {
            null
        } else {
            (ServerAddress.checkRemote(d.remote) as? AddressCheck.Invalid)?.problem
        }

    private fun format(at: Instant): String = timeFormatter.dateTime(at, sync.clock.zone())

    private data class Draft(
        val parts: AddressParts,
        val allowPlainHttp: Boolean,
        val remote: AddressParts = AddressParts(),
    )

    private data class Ui(
        val tokenSet: Boolean,
        val pinned: String?,
        val pinStatus: PinStatus,
        val busy: Boolean = false,
        val notice: Notice? = null,
        val pinPrompt: PinPrompt? = null,
        val pending: Pending? = null,
        val permissionRequest: Boolean = false,
        val permissionDenied: Boolean = false,
    )

    /** What the user asked for while the permission was missing; resumed if they allow it. */
    private enum class Pending { TEST, REPIN, SYNC, ENABLE }

    companion object {
        private val HOST_PORT = Regex("""^[^:/\s]+:\d+$""")
        private const val MAX_PORT_DIGITS = 5

        private fun remoteParts(address: String): AddressParts =
            if (address.isBlank()) AddressParts() else ServerAddress.split(address).copy(scheme = "https")

        fun factory(
            sync: SyncServices,
            timeFormatter: TimeFormatter,
        ) = viewModelFactory { initializer { SettingsViewModel(sync, timeFormatter) } }
    }
}
