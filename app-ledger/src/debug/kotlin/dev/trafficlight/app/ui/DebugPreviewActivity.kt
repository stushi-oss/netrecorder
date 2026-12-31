package dev.trafficlight.app.ui

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Density
import dev.trafficlight.app.R
import dev.trafficlight.app.domain.LedgerPage
import dev.trafficlight.app.domain.WorkspaceState
import dev.trafficlight.app.platform.AppIconResolver
import dev.trafficlight.ledger.model.RangeKind

/** Debug-only visual sample. Never registered in the release manifest. */
class DebugPreviewActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val stateName = intent.getStringExtra("state") ?: "normal"
        val forceDark = intent.getBooleanExtra("dark", false)
        val fontScale = intent.getFloatExtra("font_scale", 1f).coerceIn(1f, 2f)
        val icons = AppIconResolver(this)
        setContent {
            val baseDensity = LocalDensity.current
            val brand = stringResource(R.string.app_name)
            val callbacks = DashboardCallbacks(
                onRange = {}, onPrevious = {}, onNext = {}, onSettings = {}, onExplanation = {},
                onOpenApp = {}, onBack = {}, onOpenAccessSettings = {}, onRetry = {},
                onSaveRankingAnchor = { _, _ -> }, onSaveTrafficAnchor = { _, _ -> }, onSaveDetailAnchor = { _, _ -> },
            )
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale)) {
                TrafficLedgerTheme(darkTheme = forceDark, dynamicColor = false) {
                    when (stateName) {
                        "permission" -> TrafficWindowFrame(null, forceSingle = true) {
                            OnboardingScreen(false, {}, {}, Modifier.fillMaxSize())
                        }
                        "normal" -> TrafficWindowFrame(null, forceSingle = true) {
                            TrafficContent(
                                state = TrafficViewState(PreviewSamples.content(PreviewSamples.normal()), WorkspaceState()),
                                icons = icons,
                                title = brand,
                                callbacks = callbacks,
                                onDecline = {},
                            )
                        }
                        "incomplete" -> TrafficWindowFrame(null, forceSingle = true) {
                            TrafficContent(
                                state = TrafficViewState(PreviewSamples.content(PreviewSamples.incomplete()), WorkspaceState(rangeKind = RangeKind.MONTH)),
                                icons = icons,
                                title = brand,
                                callbacks = callbacks,
                                onDecline = {},
                            )
                        }
                        "wide", "detail" -> TrafficWindowFrame(null) { pane ->
                            val detail = stateName == "detail"
                            val workspace = WorkspaceState(
                                selectedSubjectId = if (detail) "preview-video" else null,
                                page = LedgerPage.TRAFFIC,
                            )
                            val screen = PreviewSamples.content(PreviewSamples.normal(withDetail = detail))
                            if (pane == Pane.LEFT) {
                                DashboardDualLeft(screen.dashboard, workspace.trafficAnchor, false, null, brand, callbacks)
                            } else if (pane == Pane.RIGHT) {
                                DashboardDualRight(screen.dashboard, workspace.selectedSubjectId, workspace.rankingAnchor, workspace.detailAnchor, icons, callbacks)
                            } else {
                                DashboardCompact(screen.dashboard, workspace.trafficAnchor, false, null, icons, brand, callbacks)
                            }
                        }
                        "settings" -> TrafficWindowFrame(null, forceSingle = true) {
                            SettingsScreen(PreviewSamples.content(PreviewSamples.incomplete()), {}, {}, {})
                        }
                        else -> Box(Modifier.fillMaxSize())
                    }
                }
            }
        }
    }
}
