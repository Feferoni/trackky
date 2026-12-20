package se.trackky.ui.setup

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import se.trackky.sync.AddressProblem
import se.trackky.sync.ErrorKind
import se.trackky.sync.RunOutcome
import se.trackky.sync.SetupLink
import se.trackky.sync.SetupLinkParser
import se.trackky.sync.SetupLinkProblem
import se.trackky.sync.SetupLinkResult
import se.trackky.sync.SetupResult
import se.trackky.sync.SyncResult
import se.trackky.sync.SyncServices
import timber.log.Timber

/** How setup ended, shown on the last screen. Never contains the token. */
sealed interface SetupOutcome {
    data object SyncOk : SetupOutcome

    data class SyncFailed(
        val kind: ErrorKind,
        val message: String,
    ) : SetupOutcome

    data object SyncOff : SetupOutcome

    data class Invalid(
        val problem: AddressProblem,
    ) : SetupOutcome

    data class CaMismatch(
        val expected: String,
        val actual: String,
    ) : SetupOutcome

    data class Failed(
        val kind: ErrorKind,
        val message: String,
    ) : SetupOutcome

    data object PermissionDenied : SetupOutcome
}

enum class SetupStage {
    /** No link yet (the scanner is looking). */
    WAITING,
    CONFIRM,
    APPLYING,
    DONE,
    REJECTED,
    CANCELLED,
}

/** What the screens may show: the server and the fingerprint to compare. Deliberately has no token and no raw link. */
data class SetupState(
    val stage: SetupStage = SetupStage.WAITING,
    val host: String = "",
    val port: Int = 0,
    val https: Boolean = true,
    /** Uppercase hex pairs separated by colons, as `mise run pi:ca` prints it; null for a plain-http link. */
    val fingerprint: String? = null,
    /** The remote (Tailscale) host the link carries, or null when it has none. */
    val remoteHost: String? = null,
    val rejected: SetupLinkProblem? = null,
    val outcome: SetupOutcome? = null,
    /** One-shot: launch the local network permission dialog, then call [SetupViewModel.onPermissionResult]. */
    val permissionRequest: Boolean = false,
)

/**
 * The flow behind both entry points (scanner and deep link): parse, confirm, apply, test sync.
 * The link, which holds the token, lives only in [pending]; it is never part of [state], never logged and
 * never saved (no SavedStateHandle), and it is dropped as soon as it is applied or cancelled.
 */
class SetupViewModel(
    private val sync: SyncServices,
) : ViewModel() {
    private var pending: SetupLink? = null
    private val ui = MutableStateFlow(SetupState())
    val state: StateFlow<SetupState> = ui.asStateFlow()

    /** Takes a scanned or received link. Ignored while another one is being confirmed or applied. */
    fun onLink(raw: String?) {
        if (ui.value.stage != SetupStage.WAITING && ui.value.stage != SetupStage.REJECTED) return
        when (val parsed = SetupLinkParser.parse(raw)) {
            is SetupLinkResult.Valid -> {
                val link = parsed.link
                pending = link
                Timber.i("setup link accepted for host %s", link.host)
                ui.value =
                    SetupState(
                        stage = SetupStage.CONFIRM,
                        host = link.host,
                        port = link.port,
                        https = link.isHttps,
                        fingerprint = link.caDisplay,
                        remoteHost = link.remoteHost,
                    )
            }

            is SetupLinkResult.Invalid -> {
                Timber.w("setup link rejected: %s", parsed.problem)
                pending = null
                ui.value = SetupState(stage = SetupStage.REJECTED, rejected = parsed.problem)
            }
        }
    }

    /** A rejected link was acknowledged: back to looking for another one. */
    fun retry() {
        if (ui.value.stage == SetupStage.REJECTED) ui.value = SetupState()
    }

    fun cancel() {
        pending = null
        ui.value = SetupState(stage = SetupStage.CANCELLED)
    }

    /** The user tapped Confirm. Nothing happens without it. */
    fun confirm() {
        if (ui.value.stage != SetupStage.CONFIRM || pending == null) return
        if (sync.localNetwork.isGranted()) {
            apply()
        } else {
            ui.update { it.copy(stage = SetupStage.APPLYING, permissionRequest = true) }
        }
    }

    fun onPermissionRequestLaunched() = ui.update { it.copy(permissionRequest = false) }

    fun onPermissionResult(granted: Boolean) {
        if (ui.value.stage != SetupStage.APPLYING || pending == null) return
        if (granted) {
            sync.recheckPermission()
            apply()
        } else {
            pending = null
            ui.update { it.copy(stage = SetupStage.DONE, outcome = SetupOutcome.PermissionDenied) }
        }
    }

    private fun apply() {
        val link = pending ?: return
        ui.update { it.copy(stage = SetupStage.APPLYING) }
        viewModelScope.launch {
            val result = sync.applySetup(link)
            pending = null
            val outcome =
                when (result) {
                    is SetupResult.Applied -> testSync()
                    is SetupResult.Invalid -> SetupOutcome.Invalid(result.problem)
                    is SetupResult.CaMismatch -> SetupOutcome.CaMismatch(result.expected, result.actual)
                    is SetupResult.Failed -> SetupOutcome.Failed(result.kind, result.message)
                    SetupResult.PermissionDenied -> SetupOutcome.PermissionDenied
                }
            ui.update { it.copy(stage = SetupStage.DONE, outcome = outcome) }
        }
    }

    private suspend fun testSync(): SetupOutcome =
        when (val outcome = sync.runner.runManual()) {
            is RunOutcome.Skipped -> {
                SetupOutcome.SyncOff
            }

            is RunOutcome.Done -> {
                when (val r = outcome.result) {
                    is SyncResult.Success -> SetupOutcome.SyncOk
                    is SyncResult.Failure -> SetupOutcome.SyncFailed(r.kind, r.message)
                }
            }
        }

    companion object {
        fun factory(sync: SyncServices) = viewModelFactory { initializer { SetupViewModel(sync) } }
    }
}
