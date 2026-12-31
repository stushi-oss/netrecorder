package dev.trafficlight.app.ui

import android.animation.ValueAnimator
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.union
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.trafficlight.app.R
import dev.trafficlight.app.domain.FoldObservation
import dev.trafficlight.app.domain.LedgerPage
import dev.trafficlight.app.domain.RectDp
import dev.trafficlight.app.domain.WindowFacts
import dev.trafficlight.app.domain.WindowLayout
import dev.trafficlight.app.domain.WindowPolicy
import dev.trafficlight.app.platform.AppIconResolver

val LocalMotionEnabled = staticCompositionLocalOf<Boolean> { false }

@Composable
fun TrafficRoot(
    viewModel: LedgerViewModel,
    foldObservation: FoldObservation?,
    icons: AppIconResolver,
    onExit: () -> Unit,
    onOpenUsageSettings: () -> Unit,
) {
    val state by viewModel.state.collectAsState()
    val title = stringResource(R.string.app_name)
    BackHandler {
        if (!viewModel.onBack()) onExit()
    }
    TrafficLedgerTheme {
        val callbacks = DashboardCallbacks(
                    onRange = viewModel::changeRange,
                    onPrevious = { viewModel.movePeriod(-1) },
                    onNext = { viewModel.movePeriod(1) },
                    onSettings = viewModel::openSettings,
                    onExplanation = viewModel::openExplanation,
                    onOpenApp = viewModel::openApplication,
                    onBack = { viewModel.onBack() },
                    onOpenAccessSettings = onOpenUsageSettings,
                    onRetry = viewModel::onRetry,
                    onSaveRankingAnchor = viewModel::saveRankingAnchor,
                    onSaveTrafficAnchor = viewModel::saveTrafficAnchor,
                    onSaveDetailAnchor = viewModel::saveDetailAnchor,
                )
        val trafficWorkspace = state.screen is TrafficScreenState.Content && state.workspace.page == LedgerPage.TRAFFIC
        TrafficWindowFrame(foldObservation, forceSingle = !trafficWorkspace) { pane ->
            val screen = state.screen
            if (pane != null && screen is TrafficScreenState.Content) {
                if (pane == Pane.LEFT) {
                    DashboardDualLeft(
                        dashboard = screen.dashboard,
                        workspaceAnchor = state.workspace.trafficAnchor,
                        refreshing = screen.refreshing,
                        refreshError = screen.refreshError,
                        title = title,
                        callbacks = callbacks,
                    )
                } else {
                    DashboardDualRight(
                        dashboard = screen.dashboard,
                        selectedSubjectId = state.workspace.selectedSubjectId,
                        workspaceAnchor = state.workspace.rankingAnchor,
                        detailAnchor = state.workspace.detailAnchor,
                        icons = icons,
                        callbacks = callbacks,
                    )
                }
            } else {
                TrafficContent(
                    state = state,
                    icons = icons,
                    title = title,
                    callbacks = callbacks,
                    onDecline = viewModel::declineOnboarding,
                )
            }
        }
    }
}

enum class Pane { LEFT, RIGHT, SINGLE }

/**
 * Stateless rendering entry point used by both the Activity and UI tests.
 * The plan is measured from this Activity's window facts and system insets.
 */
@Composable
fun TrafficWindowFrame(foldObservation: FoldObservation?, forceSingle: Boolean = false, content: @Composable (Pane?) -> Unit) {
    val density = LocalDensity.current
    val direction = LocalLayoutDirection.current
    val safe = WindowInsets.safeDrawing.union(WindowInsets.ime)
    val inset = with(density) {
        RectDp(
            safe.getLeft(this, direction).toDp().value,
            safe.getTop(this).toDp().value,
            safe.getRight(this, direction).toDp().value,
            safe.getBottom(this).toDp().value,
        )
    }
    val motion = remember { runCatching { ValueAnimator.areAnimatorsEnabled() }.getOrDefault(false) }
    BoxWithConstraints(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        val facts = WindowFacts(
            widthDp = maxWidth.value,
            heightDp = maxHeight.value,
            safeInsets = inset,
            fold = foldObservation,
        )
        val plan = WindowPolicy.decide(facts, allowDual = !forceSingle)
        CompositionLocalProvider(LocalMotionEnabled provides motion) {
            when (plan) {
                is WindowLayout.Single -> FittedBox(plan.content) { content(null) }
                is WindowLayout.Dual -> {
                    FittedBox(plan.left) { content(Pane.LEFT) }
                    FittedBox(plan.right) { content(Pane.RIGHT) }
                }
            }
        }
    }
}

@Composable
private fun FittedBox(bounds: RectDp, content: @Composable () -> Unit) {
    Box(
        modifier = Modifier.offset(bounds.left.dp, bounds.top.dp).size(bounds.width.dp, bounds.height.dp).clipToBounds(),
    ) {
        CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onBackground) {
            content()
        }
    }
}

@Composable
fun TrafficContent(
    state: TrafficViewState,
    icons: AppIconResolver,
    title: String,
    callbacks: DashboardCallbacks,
    onDecline: () -> Unit,
) {
    when (val screen = state.screen) {
        TrafficScreenState.Loading, TrafficScreenState.Preparing -> StartupScreen(title, preparing = true)
        is TrafficScreenState.NeedAccess -> OnboardingScreen(screen.declined, callbacks.onOpenAccessSettings, onDecline)
        is TrafficScreenState.Failure -> StartupScreen(title, preparing = false, failure = screen.message, onRetry = callbacks.onRetry)
        is TrafficScreenState.Content -> when (state.workspace.page) {
            LedgerPage.SETTINGS -> SettingsScreen(screen, callbacks.onBack, callbacks.onOpenAccessSettings, callbacks.onRetry)
            LedgerPage.EXPLANATION -> ExplanationScreen(screen.dashboard.explanation, callbacks.onBack)
            LedgerPage.TRAFFIC -> DashboardHost(screen, state.workspace, icons, title, callbacks)
        }
    }
}

@Composable
private fun DashboardHost(
    screen: TrafficScreenState.Content,
    workspace: dev.trafficlight.app.domain.WorkspaceState,
    icons: AppIconResolver,
    title: String,
    callbacks: DashboardCallbacks,
) {
    if (workspace.showsDetail) {
        val detail = screen.dashboard.detail?.takeIf { it.subjectId == workspace.selectedSubjectId }
        if (detail != null) {
            AppDetailFullScreen(detail, workspace.detailAnchor, icons, callbacks)
        } else {
            Box(Modifier.fillMaxSize()) {
                SimpleBackHeader("应用详情", callbacks.onBack)
            }
        }
        return
    }
    DashboardCompact(
        dashboard = screen.dashboard,
        workspaceAnchor = workspace.trafficAnchor,
        refreshing = screen.refreshing,
        refreshError = screen.refreshError,
        icons = icons,
        title = title,
        callbacks = callbacks,
    )
}

