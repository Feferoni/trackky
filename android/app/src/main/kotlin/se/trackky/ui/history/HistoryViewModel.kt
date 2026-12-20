package se.trackky.ui.history

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import se.trackky.Clock
import se.trackky.data.Tracker
import se.trackky.data.TrackkyData
import se.trackky.data.localDays
import timber.log.Timber
import java.time.LocalDate

data class HistoryUiState(
    val loaded: Boolean = false,
    val items: List<HistoryItem> = emptyList(),
    val filter: HistoryFilter = HistoryFilter(),
    /** Every tracker, archived ones last, for the filter chips. */
    val trackers: List<Tracker> = emptyList(),
    /** How many events the filter matches, not only the loaded ones. */
    val matchCount: Int = 0,
    val filterOpen: Boolean = false,
    val selecting: Boolean = false,
    val selected: Set<String> = emptySet(),
    val confirmDelete: Boolean = false,
)

/** Local, UI-driven part of the state: survives rotation and tab switches with the ViewModel. */
private data class Local(
    val filter: HistoryFilter = HistoryFilter(),
    val limit: Int = PAGE_SIZE,
    val filterOpen: Boolean = false,
    val selecting: Boolean = false,
    val selected: Set<String> = emptySet(),
    val confirmDelete: Boolean = false,
)

private data class Content(
    val items: List<HistoryItem>,
    val trackers: List<Tracker>,
    val matchCount: Int,
    val loadedEvents: Int,
)

private data class QueryKey(
    val filter: HistoryFilter,
    val limit: Int,
    val today: LocalDate,
)

const val PAGE_SIZE = 200

class HistoryViewModel(
    private val data: TrackkyData,
    private val clock: Clock,
) : ViewModel() {
    private val local = MutableStateFlow(Local())
    private val loadedEvents = MutableStateFlow(0)

    @OptIn(ExperimentalCoroutinesApi::class)
    private val content =
        combine(
            local.map { it.filter to it.limit }.distinctUntilChanged(),
            localDays(clock),
        ) { (filter, limit), today ->
            QueryKey(filter, limit, today)
        }.distinctUntilChanged().flatMapLatest { key ->
            val query = key.filter.toQuery(key.today, clock.zone())
            combine(
                data.history(query, key.limit),
                data.historyCount(query),
                data.allTrackers(),
            ) { events, count, trackers ->
                loadedEvents.value = events.size
                Content(groupByDay(events, trackers.associateBy { it.id }, key.today), trackers, count, events.size)
            }
        }

    val state: StateFlow<HistoryUiState> =
        combine(local, content) { l, c ->
            HistoryUiState(
                loaded = true,
                items = c.items,
                filter = l.filter,
                trackers = c.trackers,
                matchCount = c.matchCount,
                filterOpen = l.filterOpen,
                selecting = l.selecting,
                selected = l.selected,
                confirmDelete = l.confirmDelete,
            )
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), HistoryUiState())

    fun openFilter() = local.update { it.copy(filterOpen = true) }

    fun closeFilter() = local.update { it.copy(filterOpen = false) }

    /** Applies [filter] unless its custom range is backwards. Clears the selection, returns to the first page. */
    fun applyFilter(filter: HistoryFilter) {
        if (!filter.isValid) return
        if (filter != local.value.filter) {
            Timber.i("history: filter changed trackers=%d range=%s", filter.trackerIds.size, filter.range.logName())
        }
        local.update {
            if (filter == it.filter) {
                it.copy(filterOpen = false)
            } else {
                it.copy(filter = filter, limit = PAGE_SIZE, filterOpen = false, selected = emptySet())
            }
        }
    }

    fun clearFilter() = applyFilter(HistoryFilter())

    /** Asks for the next page; called when the list is scrolled near its end. */
    fun loadMore() {
        if (loadedEvents.value < local.value.limit) return
        local.update { it.copy(limit = it.limit + PAGE_SIZE) }
    }

    fun startSelecting(id: String) = local.update { it.copy(selecting = true, selected = setOf(id)) }

    fun toggle(id: String) =
        local.update {
            if (!it.selecting) it else it.copy(selected = if (id in it.selected) it.selected - id else it.selected + id)
        }

    fun exitSelecting() = local.update { it.copy(selecting = false, selected = emptySet(), confirmDelete = false) }

    /** Selects every event the current filter matches, not only the loaded ones. */
    fun selectAll() {
        val l = local.value
        if (!l.selecting) return
        viewModelScope.launch {
            val ids = data.historyIds(l.filter.toQuery(todayNow(), clock.zone()))
            local.update { if (it.selecting) it.copy(selected = ids.toSet()) else it }
        }
    }

    fun requestDelete() =
        local.update {
            if (it.selecting &&
                it.selected.isNotEmpty()
            ) {
                it.copy(confirmDelete = true)
            } else {
                it
            }
        }

    fun dismissDelete() = local.update { it.copy(confirmDelete = false) }

    fun confirmDelete() {
        val ids = local.value.selected
        local.update { it.copy(selecting = false, selected = emptySet(), confirmDelete = false) }
        if (ids.isEmpty()) return
        Timber.i("history: bulk delete count=%d", ids.size)
        viewModelScope.launch { data.deleteEvents(ids) }
    }

    private fun todayNow(): LocalDate = clock.now().atZone(clock.zone()).toLocalDate()

    companion object {
        private const val STOP_TIMEOUT_MS = 5_000L

        fun factory(
            data: TrackkyData,
            clock: Clock,
        ) = viewModelFactory { initializer { HistoryViewModel(data, clock) } }
    }
}

private fun HistoryRange.logName(): String =
    when (this) {
        HistoryRange.All -> "all"
        HistoryRange.Today -> "today"
        HistoryRange.Days7 -> "7d"
        HistoryRange.Days30 -> "30d"
        is HistoryRange.Custom -> "custom"
    }
