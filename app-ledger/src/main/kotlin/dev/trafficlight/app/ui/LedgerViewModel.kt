package dev.trafficlight.app.ui

import android.app.Application
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewmodel.CreationExtras
import androidx.lifecycle.viewModelScope
import dev.trafficlight.app.data.LedgerLoadRequest
import dev.trafficlight.app.data.LoadedTraffic
import dev.trafficlight.app.data.RuntimeTrafficRepository
import dev.trafficlight.app.data.TrafficRepository
import dev.trafficlight.app.domain.DashboardUiModel
import dev.trafficlight.app.domain.LedgerPage
import dev.trafficlight.app.domain.ListAnchor
import dev.trafficlight.app.domain.WorkspaceState
import dev.trafficlight.ledger.android.HarvestHistoryItem
import dev.trafficlight.ledger.model.LedgerMeta
import dev.trafficlight.ledger.model.PeriodRequest
import dev.trafficlight.ledger.model.PeriodResolver
import dev.trafficlight.ledger.model.PeriodWindow
import dev.trafficlight.ledger.model.RangeKind
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

data class LedgerMetaUi(
    val ledgerId: String,
    val startedText: String,
    val zoneId: String,
    val scheduleText: String,
)

data class HarvestHistoryUi(
    val occurredText: String,
    val description: String,
    val successful: Boolean,
)

sealed interface TrafficScreenState {
    data object Loading : TrafficScreenState
    data class NeedAccess(val declined: Boolean) : TrafficScreenState
    data object Preparing : TrafficScreenState
    data class Content(
        val dashboard: DashboardUiModel,
        val meta: LedgerMetaUi,
        val history: List<HarvestHistoryUi>,
        val accessPaused: Boolean,
        val refreshing: Boolean,
        val refreshError: String?,
    ) : TrafficScreenState

    data class Failure(val message: String) : TrafficScreenState
}

data class TrafficViewState(
    val screen: TrafficScreenState = TrafficScreenState.Loading,
    val workspace: WorkspaceState = WorkspaceState(),
)

/**
 * One ViewModel owns startup permission checks, refresh ordering, range
 * identity and durable workspace state. Window/layout state is intentionally
 * absent so folding only changes rendering.
 */
class LedgerViewModel(
    private val repository: TrafficRepository,
    private val savedStateHandle: SavedStateHandle,
) : ViewModel() {
    private val _state = MutableStateFlow(TrafficViewState(workspace = restoreWorkspace()))
    val state: StateFlow<TrafficViewState> = _state.asStateFlow()

    private var lastMeta: LedgerMeta? = null
    private var lastWindow: PeriodWindow? = null
    private var declined = false
    private var foregroundJob: Job? = null
    private var contentJob: Job? = null
    private var loadSequence = 0L
    private var pendingWidgetToday = false

    fun onForeground() {
        if (foregroundJob?.isActive == true) return
        foregroundJob = viewModelScope.launch {
            try {
                checkPermissionAndRefresh()
            } finally {
                foregroundJob = null
            }
        }
    }

    /** Foreground time changes are refreshed through the same coordinator. */
    fun onMinuteTick() {
        val screen = _state.value.screen
        if (screen is TrafficScreenState.Content && !screen.accessPaused) onForeground()
    }

    /** Cold launch and onNewIntent both enter today, including from an old settings/detail page. */
    fun onWidgetOpenToday() {
        pendingWidgetToday = true
        val meta = lastMeta
        if (meta != null) {
            applyPendingWidgetToday(meta)
            if (_state.value.screen is TrafficScreenState.Content) reloadWorkspace()
        }
        onForeground()
    }

    fun onRetry() {
        if (foregroundJob?.isActive == true) return
        onForeground()
    }

    fun declineOnboarding() {
        if (_state.value.screen is TrafficScreenState.NeedAccess) {
            declined = true
            _state.value = _state.value.copy(screen = TrafficScreenState.NeedAccess(declined = true))
        }
    }

    fun changeRange(kind: RangeKind) {
        val meta = lastMeta ?: return
        val today = ledgerToday(meta).toEpochDay()
        val workspace = _state.value.workspace.changeRange(kind, today)
        if (workspace == _state.value.workspace) return
        updateWorkspace(workspace)
        reloadWorkspace()
    }

    fun movePeriod(delta: Int) {
        val meta = lastMeta ?: return
        if (delta == 0) return
        val workspace = _state.value.workspace
        val now = repository.clock.instant()
        val resolver = PeriodResolver(meta)
        val anchor = workspace.anchorEpochDay?.let(java.time.LocalDate::ofEpochDay) ?: ledgerToday(meta)
        val current = resolver.resolve(PeriodRequest(workspace.rangeKind, anchor, meta.ledgerId), now)
        val target = (if (delta < 0) resolver.previous(current, now) else resolver.next(current, now)) ?: return
        val moved = workspace.moveAnchor(target.anchorLocalDate.toEpochDay())
        if (moved == workspace) return
        updateWorkspace(moved)
        reloadWorkspace()
    }

    fun openApplication(subjectId: String) {
        val current = _state.value.workspace
        val row = (_state.value.screen as? TrafficScreenState.Content)?.dashboard?.ranking?.rows
            ?.firstOrNull { it.subjectId == subjectId && it.canOpenDetail } ?: return
        if (!row.canOpenDetail) return
        updateWorkspace(current.selectApplication(subjectId))
        reloadWorkspace()
    }

    fun openSettings() {
        updateWorkspace(_state.value.workspace.openSettings())
    }

    fun openExplanation() {
        updateWorkspace(_state.value.workspace.openExplanation())
    }

    /** Returns false only when the app's own back stack is already at the traffic home. */
    fun onBack(): Boolean {
        val next = _state.value.workspace.back() ?: return false
        updateWorkspace(next)
        return true
    }

    fun saveRankingAnchor(stableKey: String?, offset: Int) {
        val anchor = ListAnchor(stableKey, offset.coerceAtLeast(0))
        if (anchor != _state.value.workspace.rankingAnchor) updateWorkspace(_state.value.workspace.saveRankingAnchor(anchor))
    }

    fun saveTrafficAnchor(stableKey: String?, offset: Int) {
        val anchor = ListAnchor(stableKey, offset.coerceAtLeast(0))
        if (anchor != _state.value.workspace.trafficAnchor) updateWorkspace(_state.value.workspace.saveTrafficAnchor(anchor))
    }

    fun saveDetailAnchor(stableKey: String?, offset: Int) {
        val anchor = ListAnchor(stableKey, offset.coerceAtLeast(0))
        if (anchor != _state.value.workspace.detailAnchor) updateWorkspace(_state.value.workspace.saveDetailAnchor(anchor))
    }

    private suspend fun checkPermissionAndRefresh() {
        val granted = runCatching { repository.usageAccessGranted() }.getOrDefault(false)
        runCatching { repository.syncWidgetAccessState(granted) }
        val existing = runCatching { repository.existingMeta() }.getOrNull()
        if (existing == null) {
            if (!granted) {
                _state.value = _state.value.copy(screen = TrafficScreenState.NeedAccess(declined))
                return
            }
            initializeFromAuthorization()
            return
        }
        lastMeta = existing
        applyPendingWidgetToday(existing)
        if (!granted) {
            showPaused(existing)
            return
        }
        refreshAuthorized(existing)
    }

    private suspend fun initializeFromAuthorization() {
        _state.value = _state.value.copy(screen = TrafficScreenState.Preparing)
        val preexisting = runCatching { repository.existingMeta() }.getOrNull()
        if (preexisting != null) {
            lastMeta = preexisting
            applyPendingWidgetToday(preexisting)
            refreshAuthorized(preexisting)
            return
        }
        val created = try {
            repository.initializeAndSchedule()
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            // A schedule error can occur after ledger metadata was durably
            // created. Never replace that original enabledAt or zone.
            val recovered = runCatching { repository.existingMeta() }.getOrNull()
            if (recovered == null) {
                _state.value = _state.value.copy(screen = TrafficScreenState.Failure("账本初始化失败，请重试。"))
                return
            }
            lastMeta = recovered
            applyPendingWidgetToday(recovered)
            refreshAuthorized(recovered, setupWarning = true)
            return
        }
        lastMeta = created
        applyPendingWidgetToday(created)
        refreshAuthorized(created)
    }

    private suspend fun refreshAuthorized(meta: LedgerMeta, setupWarning: Boolean = false) {
        val previous = _state.value.screen as? TrafficScreenState.Content
        if (previous == null) _state.value = _state.value.copy(screen = TrafficScreenState.Preparing)
        else _state.value = _state.value.copy(screen = previous.copy(refreshing = true, refreshError = null))
        runCatching { repository.ensurePeriodicSchedule() }
        val report = try {
            repository.refresh()
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            loadAfterRefresh(meta, accessPaused = false, error = "本次更新没有成功，已保留上次记录的数据。")
            return
        }
        if (report.outcome == "DENIED" || !report.accessGranted) {
            loadAfterRefresh(meta, accessPaused = true, error = null)
            return
        }
        val warning = when {
            setupWarning -> "后台更新计划暂未安排；前台刷新仍可使用。"
            report.outcome == "ERROR" -> "本次更新没有成功，已保留上次记录的数据。"
            report.outcome == "CLOCK_REGRESSION" -> "设备时间发生倒退，本次结果没有写入；旧数据保持可用。"
            else -> null
        }
        loadAfterRefresh(meta, accessPaused = false, error = warning)
    }

    private suspend fun showPaused(meta: LedgerMeta) {
        loadAfterRefresh(meta, accessPaused = true, error = null)
    }

    private suspend fun loadAfterRefresh(meta: LedgerMeta, accessPaused: Boolean, error: String?) {
        val loaded = try {
            repository.load(loadRequest(), accessPaused)
        } catch (error: CancellationException) {
            throw error
        } catch (failure: Throwable) {
            val previous = _state.value.screen as? TrafficScreenState.Content
            if (previous != null) {
                _state.value = _state.value.copy(
                    screen = previous.copy(
                        accessPaused = accessPaused,
                        refreshing = false,
                        refreshError = error ?: "数据读取失败，已保留上次记录的数据。",
                    ),
                )
            } else {
                _state.value = _state.value.copy(screen = TrafficScreenState.Failure("暂时无法读取本机账本，请重试。"))
            }
            return
        }
        val history = runCatching { repository.recentHistory() }.getOrDefault(emptyList())
        lastMeta = loaded.meta
        applyPendingWidgetToday(loaded.meta)
        lastWindow = loaded.window
        val workspace = _state.value.workspace.copy(ledgerId = loaded.meta.ledgerId.value)
        updateWorkspace(workspace)
        if (_state.value.screen is TrafficScreenState.Loading || _state.value.screen is TrafficScreenState.Preparing ||
            _state.value.screen is TrafficScreenState.NeedAccess
        ) {
            _state.value = _state.value.copy(
                screen = content(loaded, history, accessPaused, refreshing = false, error = error),
            )
        } else {
            _state.value = _state.value.copy(
                screen = content(loaded, history, accessPaused, refreshing = false, error = error),
            )
        }
    }

    private fun content(
        loaded: LoadedTraffic,
        history: List<HarvestHistoryItem>,
        accessPaused: Boolean,
        refreshing: Boolean,
        error: String?,
    ): TrafficScreenState.Content {
        val zone = loaded.meta.zoneId
        return TrafficScreenState.Content(
            dashboard = loaded.dashboard,
            meta = LedgerMetaUi(
                ledgerId = loaded.meta.ledgerId.value,
                startedText = loaded.meta.enabledAtUtc.atZone(zone).format(DateTimeFormatter.ofPattern("yyyy年M月d日 HH:mm")),
                zoneId = zone.id,
                scheduleText = "每 6 小时尝试更新一次（由系统择机执行）",
            ),
            history = history.map { item -> historyUi(item, zone) },
            accessPaused = accessPaused,
            refreshing = refreshing,
            refreshError = error,
        )
    }

    private fun historyUi(item: HarvestHistoryItem, zone: ZoneId): HarvestHistoryUi {
        val trigger = when (item.trigger) {
            "FOREGROUND" -> "前台刷新"
            "MANUAL" -> "手动更新"
            "WORKER" -> "后台更新"
            "WIDGET" -> "组件更新"
            else -> "更新"
        }
        val outcome = when (item.outcome) {
            "COMPLETE" -> "完成"
            "PARTIAL" -> "完成，但部分数据仍不完整"
            "DENIED" -> "未获得用量访问"
            "ERROR" -> "失败"
            "CLOCK_REGRESSION" -> "时钟倒退，未写入"
            "NO_WORK" -> "暂无需要更新的数据"
            else -> if (item.outcome.startsWith("FATAL:")) "运行失败" else item.outcome
        }
        return HarvestHistoryUi(
            occurredText = item.occurredAtUtc.atZone(zone).format(DateTimeFormatter.ofPattern("M月d日 HH:mm")),
            description = "$trigger · $outcome",
            successful = item.outcome in setOf("COMPLETE", "PARTIAL", "NO_WORK"),
        )
    }

    private fun reloadWorkspace() {
        if (_state.value.screen !is TrafficScreenState.Content) return
        contentJob?.cancel()
        val sequence = ++loadSequence
        val request = loadRequest()
        val paused = (_state.value.screen as? TrafficScreenState.Content)?.accessPaused ?: false
        contentJob = viewModelScope.launch {
            val loaded = try {
                repository.load(request, paused)
            } catch (error: CancellationException) {
                throw error
            } catch (_: Throwable) {
                val current = _state.value.screen as? TrafficScreenState.Content ?: return@launch
                if (sequence == loadSequence) {
                    _state.value = _state.value.copy(screen = current.copy(refreshError = "这个周期暂时无法读取，请稍后重试。"))
                }
                return@launch
            }
            if (sequence != loadSequence) return@launch
            lastMeta = loaded.meta
            lastWindow = loaded.window
            val current = _state.value.screen as? TrafficScreenState.Content ?: return@launch
            val history = runCatching { repository.recentHistory() }.getOrDefault(emptyList())
            _state.value = _state.value.copy(
                screen = current.copy(
                    dashboard = loaded.dashboard,
                    meta = current.meta.copy(ledgerId = loaded.meta.ledgerId.value),
                    history = history.map { historyUi(it, loaded.meta.zoneId) },
                ),
            )
        }
    }

    private fun loadRequest(): LedgerLoadRequest {
        val meta = lastMeta ?: error("ledger is not ready")
        val workspace = _state.value.workspace
        val anchor = workspace.anchorEpochDay?.let(java.time.LocalDate::ofEpochDay) ?: ledgerToday(meta)
        return LedgerLoadRequest(workspace.rangeKind, anchor, workspace.selectedSubjectId)
    }

    private fun ledgerToday(meta: LedgerMeta): java.time.LocalDate =
        repository.clock.instant().atZone(meta.zoneId).toLocalDate()

    private fun updateWorkspace(workspace: WorkspaceState) {
        _state.value = _state.value.copy(workspace = workspace)
        persistWorkspace(workspace)
    }

    private fun applyPendingWidgetToday(meta: LedgerMeta) {
        if (!pendingWidgetToday) return
        pendingWidgetToday = false
        val today = ledgerToday(meta).toEpochDay()
        updateWorkspace(_state.value.workspace.openToday(today))
    }

    private fun restoreWorkspace(): WorkspaceState {
        val kind = savedStateHandle.get<String>(KEY_RANGE)?.let { runCatching { RangeKind.valueOf(it) }.getOrNull() } ?: RangeKind.MONTH
        val page = savedStateHandle.get<String>(KEY_PAGE)?.let { runCatching { LedgerPage.valueOf(it) }.getOrNull() } ?: LedgerPage.TRAFFIC
        val ledger = savedStateHandle.get<String>(KEY_LEDGER) ?: "primary-ledger"
        val anchor = savedStateHandle.get<Long>(KEY_ANCHOR) ?: savedStateHandle.get<Long>(KEY_ANCHOR_COMPAT)
        return WorkspaceState(
            ledgerId = ledger,
            rangeKind = kind,
            anchorEpochDay = anchor,
            selectedSubjectId = savedStateHandle.get<String>(KEY_SELECTED),
            page = page,
            rankingAnchor = ListAnchor(savedStateHandle.get<String>(KEY_RANK_KEY), savedStateHandle.get<Int>(KEY_RANK_OFFSET) ?: 0),
            trafficAnchor = ListAnchor(savedStateHandle.get<String>(KEY_TRAFFIC_KEY), savedStateHandle.get<Int>(KEY_TRAFFIC_OFFSET) ?: 0),
            detailAnchor = ListAnchor(savedStateHandle.get<String>(KEY_DETAIL_KEY), savedStateHandle.get<Int>(KEY_DETAIL_OFFSET) ?: 0),
        )
    }

    private fun persistWorkspace(workspace: WorkspaceState) {
        savedStateHandle[KEY_LEDGER] = workspace.ledgerId
        savedStateHandle[KEY_RANGE] = workspace.rangeKind.name
        workspace.anchorEpochDay?.let { savedStateHandle[KEY_ANCHOR] = it }
        savedStateHandle[KEY_SELECTED] = workspace.selectedSubjectId
        savedStateHandle[KEY_PAGE] = workspace.page.name
        savedStateHandle[KEY_RANK_KEY] = workspace.rankingAnchor.stableKey
        savedStateHandle[KEY_RANK_OFFSET] = workspace.rankingAnchor.offset
        savedStateHandle[KEY_TRAFFIC_KEY] = workspace.trafficAnchor.stableKey
        savedStateHandle[KEY_TRAFFIC_OFFSET] = workspace.trafficAnchor.offset
        savedStateHandle[KEY_DETAIL_KEY] = workspace.detailAnchor.stableKey
        savedStateHandle[KEY_DETAIL_OFFSET] = workspace.detailAnchor.offset
    }

    companion object {
        private const val KEY_LEDGER = "ledger_id"
        private const val KEY_RANGE = "range_kind"
        private const val KEY_ANCHOR = "anchor_local_date_epoch_day"
        private const val KEY_ANCHOR_COMPAT = "period_anchor_epoch_day"
        private const val KEY_SELECTED = "selected_subject_id"
        private const val KEY_PAGE = "page"
        private const val KEY_RANK_KEY = "ranking_anchor_key"
        private const val KEY_RANK_OFFSET = "ranking_anchor_offset"
        private const val KEY_TRAFFIC_KEY = "traffic_anchor_key"
        private const val KEY_TRAFFIC_OFFSET = "traffic_anchor_offset"
        private const val KEY_DETAIL_KEY = "detail_anchor_key"
        private const val KEY_DETAIL_OFFSET = "detail_anchor_offset"
    }
}

class LedgerViewModelFactory(private val application: Application) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>, extras: CreationExtras): T =
        LedgerViewModel(RuntimeTrafficRepository(application), extras.createSavedStateHandle()) as T
}
