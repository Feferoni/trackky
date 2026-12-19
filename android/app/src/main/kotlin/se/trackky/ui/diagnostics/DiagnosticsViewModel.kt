package se.trackky.ui.diagnostics

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import se.trackky.diagnostics.DiagnosticsSnapshot
import se.trackky.diagnostics.DiagnosticsSource
import timber.log.Timber
import java.io.File

data class DiagnosticsState(
    val loaded: Boolean = false,
    val snapshot: DiagnosticsSnapshot? = null,
    val logTail: List<String> = emptyList(),
    val sharing: Boolean = false,
)

sealed interface DiagnosticsEvent {
    class ShareReady(
        val zip: File,
    ) : DiagnosticsEvent

    data object ShareFailed : DiagnosticsEvent
}

class DiagnosticsViewModel(
    private val source: DiagnosticsSource,
) : ViewModel() {
    private val mutable = MutableStateFlow(DiagnosticsState())
    val state: StateFlow<DiagnosticsState> = mutable.asStateFlow()

    private val eventsFlow = MutableSharedFlow<DiagnosticsEvent>(extraBufferCapacity = 1)
    val events: SharedFlow<DiagnosticsEvent> = eventsFlow.asSharedFlow()

    init {
        refresh()
    }

    fun refresh() {
        viewModelScope.launch {
            val snapshot = source.snapshot()
            val tail = source.logTail()
            mutable.update { it.copy(loaded = true, snapshot = snapshot, logTail = tail) }
        }
    }

    fun share() {
        if (mutable.value.sharing) return
        mutable.update { it.copy(sharing = true) }
        viewModelScope.launch {
            try {
                eventsFlow.emit(DiagnosticsEvent.ShareReady(source.buildShareZip()))
            } catch (e: Exception) {
                Timber.w(e, "building the diagnostics zip failed")
                eventsFlow.emit(DiagnosticsEvent.ShareFailed)
            } finally {
                mutable.update { it.copy(sharing = false) }
            }
        }
    }

    companion object {
        fun factory(source: DiagnosticsSource) = viewModelFactory { initializer { DiagnosticsViewModel(source) } }
    }
}
