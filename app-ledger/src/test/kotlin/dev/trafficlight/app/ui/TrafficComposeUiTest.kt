package dev.trafficlight.app.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import dev.trafficlight.app.BuildConfig
import dev.trafficlight.app.domain.WorkspaceState
import dev.trafficlight.app.platform.AppIconResolver
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w360dp-h800dp-xhdpi")
class TrafficComposeUiTest {
    @get:Rule val compose = createComposeRule()

    private val callbacks = DashboardCallbacks(
        onRange = {}, onPrevious = {}, onNext = {}, onSettings = {}, onExplanation = {},
        onOpenApp = {}, onBack = {}, onOpenAccessSettings = {}, onRetry = {},
        onSaveRankingAnchor = { _, _ -> }, onSaveTrafficAnchor = { _, _ -> }, onSaveDetailAnchor = { _, _ -> },
    )

    @Test fun onboardingExplainsAccessInLightTheme() {
        var requested = false
        compose.setContent {
            TrafficLedgerTheme(darkTheme = false, dynamicColor = false) {
                OnboardingScreen(false, onAuthorize = { requested = true }, onDecline = {})
            }
        }
        compose.onNodeWithText("开始记录你的流量").assertIsDisplayed()
        compose.onNodeWithText("netrecorder").assertIsDisplayed()
        compose.onNodeWithText("只读取用量与网络类型").assertIsDisplayed()
        compose.onNodeWithText("前往系统设置授权").assertIsDisplayed()
        if (requested) error("button must only be invoked by a click")
        compose.onNodeWithText("前往系统设置授权").performClick()
        if (!requested) error("authorization button did not open the system-settings callback")
    }

    @Test fun compactDashboardKeepsTemporaryAndPartialLabelsInDarkTheme() {
        compose.setContent {
            val icons = AppIconResolver(LocalContext.current)
            TrafficLedgerTheme(darkTheme = true, dynamicColor = false) {
                DashboardCompact(
                    dashboard = PreviewSamples.normal(),
                    workspaceAnchor = WorkspaceState().trafficAnchor,
                    refreshing = false,
                    refreshError = null,
                    icons = icons,
                    title = "netrecorder",
                    callbacks = callbacks,
                )
            }
        }
        compose.onNodeWithText("netrecorder").assertIsDisplayed()
        compose.onNodeWithText("86.4").assertIsDisplayed()
        compose.onNodeWithText("含今日临时 3.8 GB · 截至 10:32").assertIsDisplayed()
        compose.onNodeWithText("部分覆盖").assertDoesNotExist()
    }

    @Test fun largeFontIncompleteStateKeepsHonestLabelsInsteadOfSharePercentages() {
        compose.setContent {
            val icons = AppIconResolver(LocalContext.current)
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, 1.5f)) {
                TrafficLedgerTheme(darkTheme = false, dynamicColor = false) {
                    Column {
                        NoticeCard(PreviewSamples.incomplete().summaryNotice!!)
                        RankingHeading(PreviewSamples.incomplete().ranking)
                        RankingRow(PreviewSamples.incomplete().ranking.rows.first(), icons, {})
                    }
                }
            }
        }
        compose.onNodeWithText("本月数据不完整").assertIsDisplayed()
        compose.onNodeWithText("已知部分").assertIsDisplayed()
        compose.onNodeWithText("不完整结果不显示占比；未归因和系统差额单列保留。").assertDoesNotExist()
        compose.onNodeWithText("24%").assertDoesNotExist()
    }

    @Test fun settingsAboutShowsFormalBrandDebugDevelopmentAndLegalNotices() {
        compose.setContent {
            TrafficLedgerTheme(darkTheme = false, dynamicColor = false) {
                SettingsScreen(PreviewSamples.content(PreviewSamples.incomplete()), {}, {}, {})
            }
        }
        compose.onNodeWithText("关于 netrecorder").assertExists()
        compose.onNodeWithText("app.trafficlight.ledger.debug").assertExists()
        compose.onNodeWithText("开发构建（debug 签名）").assertExists()
        compose.onNodeWithText(BuildConfig.VERSION_NAME).assertExists()
        compose.onNodeWithText("GNU General Public License v3.0（GPLv3）").assertExists()
        compose.onNodeWithText("https://github.com/stushi-oss/netrecorder").assertExists()
        compose.onNodeWithText("Traffic Light（leekleak/traffic-light）").assertExists()
        compose.onNodeWithText("GPLv3 开源归属", substring = true).assertExists()
    }
}
