package dev.trafficlight.app.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.trafficlight.app.domain.AppDetailUi
import dev.trafficlight.app.domain.DashboardUiModel
import dev.trafficlight.app.domain.ListAnchor
import dev.trafficlight.app.domain.NoticeTone
import dev.trafficlight.app.domain.NoticeUi
import dev.trafficlight.ledger.model.RangeKind
import dev.trafficlight.app.platform.AppIconBadge
import dev.trafficlight.app.platform.AppIconResolver
import kotlinx.coroutines.flow.distinctUntilChanged

data class DashboardCallbacks(
    val onRange: (RangeKind) -> Unit,
    val onPrevious: () -> Unit,
    val onNext: () -> Unit,
    val onSettings: () -> Unit,
    val onExplanation: () -> Unit,
    val onOpenApp: (String) -> Unit,
    val onBack: () -> Unit,
    val onOpenAccessSettings: () -> Unit,
    val onRetry: () -> Unit,
    val onSaveRankingAnchor: (String?, Int) -> Unit,
    val onSaveTrafficAnchor: (String?, Int) -> Unit,
    val onSaveDetailAnchor: (String?, Int) -> Unit,
)

@Composable
private fun rememberAnchoredListState(
    anchor: ListAnchor,
    keys: List<String>,
    onAnchor: (String?, Int) -> Unit,
): LazyListState {
    val initialIndex = remember(anchor.stableKey) {
        anchor.stableKey?.let(keys::indexOf)?.takeIf { it >= 0 } ?: 0
    }
    val state = rememberLazyListState(
        initialFirstVisibleItemIndex = initialIndex,
        initialFirstVisibleItemScrollOffset = anchor.offset,
    )
    LaunchedEffect(state, keys) {
        snapshotFlow { state.firstVisibleItemIndex to state.firstVisibleItemScrollOffset }
            .distinctUntilChanged()
            .collect { (index, offset) ->
                // Layout-time clamping and window changes do not overwrite the
                // saved semantic anchor. Only a user scroll updates it.
                if (state.isScrollInProgress) onAnchor(keys.getOrNull(index), offset)
            }
    }
    return state
}

@Composable
fun DashboardCompact(
    dashboard: DashboardUiModel,
    workspaceAnchor: ListAnchor,
    refreshing: Boolean,
    refreshError: String?,
    icons: AppIconResolver,
    title: String,
    callbacks: DashboardCallbacks,
    modifier: Modifier = Modifier,
) {
    val keys = remember(dashboard.ranking.rows, dashboard.period.rangeLabel) {
        buildList {
            add("controls")
            add("summary")
            add("status")
            add("trend")
            add("ranking-heading")
            dashboard.ranking.rows.forEach { add("rank-${it.stableKey}") }
            add("ranking-notice")
        }
    }
    val list = rememberAnchoredListState(workspaceAnchor, keys, callbacks.onSaveTrafficAnchor)
    LazyColumn(
        state = list,
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item(key = "controls") {
            Column {
                TrafficTopBar(title, callbacks.onSettings)
                PeriodTabs(dashboard.period.rangeLabel.toRangeKind(), callbacks.onRange)
                PeriodNavigator(
                    headline = dashboard.period.headline,
                    canPrevious = dashboard.period.canGoPrevious,
                    canNext = dashboard.period.canGoNext,
                    onPrevious = callbacks.onPrevious,
                    onNext = callbacks.onNext,
                )
                if (refreshing) RefreshProgress(Modifier.padding(bottom = 4.dp))
            }
        }
        item(key = "summary") { SummaryCard(dashboard.summary) }
        item(key = "status") { StatusBlock(dashboard, refreshError, callbacks) }
        item(key = "trend") { TrendChartCard(dashboard.trend) }
        item(key = "ranking-heading") { RankingHeading(dashboard.ranking) }
        dashboard.ranking.rows.forEach { row ->
            item(key = "rank-${row.stableKey}") {
                RankingRow(
                    row = row,
                    icons = icons,
                    compact = true,
                    onOpen = { id ->
                        // Preserve both semantic anchors before the full-page
                        // detail replaces this list (compact and multi-window
                        // layouts can restore a different viewport).
                        val index = list.firstVisibleItemIndex.coerceIn(0, keys.lastIndex)
                        callbacks.onSaveTrafficAnchor(keys[index], list.firstVisibleItemScrollOffset)
                        callbacks.onSaveRankingAnchor("rank-${row.stableKey}", 0)
                        callbacks.onOpenApp(id)
                    },
                )
            }
        }
        item(key = "ranking-notice") { RankingNotice(dashboard.ranking) }
    }
}

@Composable
private fun StatusBlock(dashboard: DashboardUiModel, refreshError: String?, callbacks: DashboardCallbacks) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (refreshError != null) {
            NoticeCard(
                NoticeUi(
                    title = "本次刷新未完成",
                    message = refreshError,
                    tone = NoticeTone.ERROR,
                    actionLabel = "重试",
                ),
                onAction = callbacks.onRetry,
            )
        }
        dashboard.summaryNotice?.let { notice ->
            val action = when (notice.actionLabel) {
                "重新授权" -> callbacks.onOpenAccessSettings
                "重试" -> callbacks.onRetry
                else -> null
            }
            NoticeCard(notice, onAction = action)
        }
        TextButton(onClick = callbacks.onExplanation, modifier = Modifier.heightIn(min = 48.dp)) {
            Text("数据说明 · 查看来源、覆盖与冲突", fontWeight = FontWeight.SemiBold)
        }
    }
}

@Composable
fun DashboardDualLeft(
    dashboard: DashboardUiModel,
    workspaceAnchor: ListAnchor,
    refreshing: Boolean,
    refreshError: String?,
    title: String,
    callbacks: DashboardCallbacks,
    modifier: Modifier = Modifier,
) {
    val keys = remember { listOf("controls", "summary", "status", "trend") }
    val list = rememberAnchoredListState(workspaceAnchor, keys, callbacks.onSaveTrafficAnchor)
    LazyColumn(
        state = list,
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item("controls") {
            Column {
                TrafficTopBar(title, callbacks.onSettings)
                PeriodTabs(dashboard.period.rangeLabel.toRangeKind(), callbacks.onRange)
                PeriodNavigator(
                    dashboard.period.headline,
                    dashboard.period.canGoPrevious,
                    dashboard.period.canGoNext,
                    callbacks.onPrevious,
                    callbacks.onNext,
                )
                if (refreshing) RefreshProgress(Modifier.padding(bottom = 4.dp))
            }
        }
        item("summary") { SummaryCard(dashboard.summary) }
        item("status") { StatusBlock(dashboard, refreshError, callbacks) }
        item("trend") { TrendChartCard(dashboard.trend) }
    }
}

@Composable
fun DashboardDualRight(
    dashboard: DashboardUiModel,
    selectedSubjectId: String?,
    workspaceAnchor: ListAnchor,
    detailAnchor: ListAnchor,
    icons: AppIconResolver,
    callbacks: DashboardCallbacks,
    modifier: Modifier = Modifier,
) {
    val motionEnabled = LocalMotionEnabled.current
    AnimatedContent(
        targetState = selectedSubjectId,
        transitionSpec = {
            if (motionEnabled) {
                fadeIn(tween(170)) togetherWith fadeOut(tween(120))
            } else fadeIn(tween(0)) togetherWith fadeOut(tween(0))
        },
        label = "right pane ranking/detail",
        modifier = modifier.fillMaxSize(),
    ) { selected ->
        if (selected == null) {
            RankingPane(dashboard, workspaceAnchor, icons, callbacks, Modifier.fillMaxSize())
        } else {
            val detail = dashboard.detail?.takeIf { it.subjectId == selected }
            if (detail != null) {
                AppDetailPane(detail, detailAnchor, icons, callbacks, Modifier.fillMaxSize())
            } else {
                DetailLoading(callbacks.onBack)
            }
        }
    }
}

@Composable
private fun RankingPane(
    dashboard: DashboardUiModel,
    anchor: ListAnchor,
    icons: AppIconResolver,
    callbacks: DashboardCallbacks,
    modifier: Modifier,
) {
    val keys = remember(dashboard.ranking.rows) {
        buildList {
            add("ranking-heading")
            dashboard.ranking.rows.forEach { add("rank-${it.stableKey}") }
            add("ranking-notice")
        }
    }
    val list = rememberAnchoredListState(anchor, keys, callbacks.onSaveRankingAnchor)
    LazyColumn(
        state = list,
        modifier = modifier,
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item("ranking-heading") { RankingHeading(dashboard.ranking) }
        dashboard.ranking.rows.forEach { row ->
            item("rank-${row.stableKey}") {
                RankingRow(
                    row = row,
                    icons = icons,
                    onOpen = { id ->
                        val index = list.firstVisibleItemIndex.coerceIn(0, keys.lastIndex)
                        callbacks.onSaveRankingAnchor(keys[index], list.firstVisibleItemScrollOffset)
                        callbacks.onOpenApp(id)
                    },
                )
            }
        }
        item("ranking-notice") { RankingNotice(dashboard.ranking) }
    }
}

@Composable
fun AppDetailFullScreen(
    detail: AppDetailUi,
    anchor: ListAnchor,
    icons: AppIconResolver,
    callbacks: DashboardCallbacks,
    modifier: Modifier = Modifier,
) {
    AppDetailPane(detail, anchor, icons, callbacks, modifier.fillMaxSize())
}

@Composable
private fun AppDetailPane(
    detail: AppDetailUi,
    anchor: ListAnchor,
    icons: AppIconResolver,
    callbacks: DashboardCallbacks,
    modifier: Modifier,
) {
    val keys = remember { listOf("detail-header", "detail-summary", "detail-trend", "detail-composition", "detail-explanation") }
    val list = rememberAnchoredListState(anchor, keys, callbacks.onSaveDetailAnchor)
    LazyColumn(
        state = list,
        modifier = modifier,
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item("detail-header") { DetailHeader(detail, icons, callbacks.onBack) }
        item("detail-summary") { SummaryCard(detail.summary, detail = true) }
        item("detail-trend") { TrendChartCard(detail.trend) }
        item("detail-composition") { CompositionCard(detail.composition) }
        item("detail-explanation") {
            TextButton(onClick = callbacks.onExplanation, modifier = Modifier.heightIn(min = 48.dp)) {
                Text("数据说明 · 与当前周期同一口径", fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

@Composable
private fun DetailHeader(detail: AppDetailUi, icons: AppIconResolver, onBack: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 60.dp), verticalAlignment = Alignment.CenterVertically) {
        androidx.compose.material3.IconButton(onClick = onBack, modifier = Modifier.size(48.dp)) {
            Text("‹", fontSize = 30.sp, color = MaterialTheme.colorScheme.onSurface)
        }
        AppIconBadge(detail.label, detail.initial, detail.currentPackageName, icons, size = 38.dp, emphasized = true)
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(detail.label, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.ExtraBold, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.semantics { heading() })
            Text(detail.periodLabel, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2)
        }
    }
}

@Composable
private fun DetailLoading(onBack: () -> Unit) {
    Column(Modifier.fillMaxSize().padding(16.dp)) {
        SimpleBackHeader("应用详情", onBack)
        Text("正在读取这个周期的同一份账本快照…", color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 24.dp))
    }
}

private fun String.toRangeKind(): RangeKind = when (this) {
    "日" -> RangeKind.DAY
    "周" -> RangeKind.WEEK
    "月" -> RangeKind.MONTH
    "年" -> RangeKind.YEAR
    else -> RangeKind.ALL
}
