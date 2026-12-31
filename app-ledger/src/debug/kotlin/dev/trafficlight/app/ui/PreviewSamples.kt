package dev.trafficlight.app.ui

import dev.trafficlight.app.domain.AppDetailUi
import dev.trafficlight.app.domain.BadgeTone
import dev.trafficlight.app.domain.DashboardUiModel
import dev.trafficlight.app.domain.DataExplanationUi
import dev.trafficlight.app.domain.FormattedAmount
import dev.trafficlight.app.domain.NetworkCompositionUi
import dev.trafficlight.app.domain.NoticeTone
import dev.trafficlight.app.domain.NoticeUi
import dev.trafficlight.app.domain.PeriodUi
import dev.trafficlight.app.domain.RankingRowUi
import dev.trafficlight.app.domain.RankingUi
import dev.trafficlight.app.domain.TrendPointUi
import dev.trafficlight.app.domain.TrendUi
import dev.trafficlight.app.domain.UsageSummaryUi
import dev.trafficlight.ledger.model.SubjectKind
import java.math.BigInteger

/** Synthetic, private-debug preview data. These numbers never enter production flows. */
object PreviewSamples {
    private fun amount(value: String, unit: String) = FormattedAmount(value, unit, "$value $unit", "$value $unit")
    private fun point(label: String, cell: Long, wifi: Long, provisional: Boolean = false, partial: Boolean = false) =
        TrendPointUi(label, label, BigInteger.valueOf(cell), BigInteger.valueOf(wifi), provisional, partial)

    private fun trend(title: String, compact: Boolean = false): TrendUi {
        val points = listOf(
            point("1日", 12_400_000_000, 15_300_000_000),
            point("4日", 14_100_000_000, 16_800_000_000),
            point("8日", 18_200_000_000, 15_900_000_000),
            point("11日", 15_800_000_000, 18_400_000_000),
            point("15日", 17_100_000_000, 19_300_000_000),
            point("18日", 21_000_000_000, 16_700_000_000),
            point("22日", 18_500_000_000, 20_100_000_000),
            point("25日", 16_800_000_000, 18_900_000_000),
            point("28日", 20_400_000_000, 22_500_000_000),
            point("今日", 10_900_000_000, 11_800_000_000, provisional = true),
        )
        return TrendUi(title, points, "$title，共 ${points.size} 个有观测的时间点；今日 22.7 GB（临时）", null)
    }

    private val rows = listOf(
        RankingRowUi("app:video", "preview-video", SubjectKind.APPLICATION, "视频", "视", null, amount("12.4", "GB"), amount("9.7", "GB"), amount("22.1", "GB"), .56f, .44f, "24%", true, null, false),
        RankingRowUi("app:browser", "preview-browser", SubjectKind.APPLICATION, "浏览器", "浏", null, amount("6.2", "GB"), amount("11.6", "GB"), amount("17.8", "GB"), .35f, .65f, "19%", true, null, false),
        RankingRowUi("app:chat", "preview-chat", SubjectKind.APPLICATION, "微信", "微", null, amount("7.8", "GB"), amount("6.4", "GB"), amount("14.2", "GB"), .55f, .45f, "15%", true, null, false),
        RankingRowUi("app:maps", "preview-maps", SubjectKind.APPLICATION, "地图", "图", null, amount("6.1", "GB"), amount("5.2", "GB"), amount("11.3", "GB"), .54f, .46f, "12%", true, null, false),
        RankingRowUi("special:HOTSPOT", null, SubjectKind.HOTSPOT, "热点共享", "热", null, amount("—", ""), amount("—", ""), amount("4.6", "GB"), null, null, "5%", false, "系统单独归类的热点用量，不打开普通应用详情。", false),
    )

    private val normalSummary = UsageSummaryUi(
        title = "本月设备用量",
        badge = "完整设备口径",
        badgeTone = BadgeTone.PRIMARY,
        total = amount("86.4", "GB"),
        cellular = amount("42.8", "GB"),
        wifi = amount("43.6", "GB"),
        provisionalLine = "含今日临时 3.8 GB · 截至 10:32",
        coverageLine = null,
        hasProvisional = true,
        knownZero = false,
    )

    private val explanation = DataExplanationUi(
        sources = listOf("来源：Android NetworkStats，只读取蜂窝与 Wi‑Fi 的本机汇总。", "蜂窝：读取正常；Wi‑Fi：读取正常。", "对账：设备总量较高，正差额单列；排行整体：可以闭合。"),
        coverage = listOf("完整自然周期：11月30日 00:00 至 12月31日 10:32", "部分首日：12月31日 14:20 起"),
        gaps = listOf("当前周期没有已记录的覆盖缺口。"),
        conflicts = listOf("已确认数据的设备总量与应用明细没有记录到冲突。"),
        safeNote = "这里显示的是本机系统观测值，不保证与运营商账单逐字节一致。",
    )

    fun normal(withDetail: Boolean = false): DashboardUiModel {
        val summary = normalSummary
        val detail = if (withDetail) AppDetailUi(
            subjectId = "preview-video",
            label = "视频",
            initial = "视",
            currentPackageName = null,
            periodLabel = "2026年12月 · 本月",
            summary = summary.copy(
                title = "本月用量 · 与左栏同周期",
                badge = "含今日临时",
                badgeTone = BadgeTone.SECONDARY,
                total = amount("22.1", "GB"),
                cellular = amount("12.4", "GB"),
                wifi = amount("9.7", "GB"),
                provisionalLine = "含今日临时 1.2 GB · 截至 10:32",
            ),
            trend = trend("每日变化"),
            composition = NetworkCompositionUi(
                cellular = amount("12.4", "GB"),
                wifi = amount("9.7", "GB"),
                cellularFraction = .56f,
                wifiFraction = .44f,
                summary = "蜂窝 56% · Wi‑Fi 44%",
                accessibleSummary = "网络构成，蜂窝 56%，12.4 GB；Wi‑Fi 44%，9.7 GB",
            ),
        ) else null
        return DashboardUiModel(
            period = PeriodUi("月", "2026年12月 · 本月", canGoPrevious = true, canGoNext = false),
            summary = summary,
            summaryNotice = null,
            trend = trend("每日用量"),
            ranking = RankingUi(
                title = "应用排行",
                statusLabel = "完整设备口径",
                statusTone = BadgeTone.SECONDARY,
                rows = rows,
                notice = NoticeUi("含今日临时", "今日尚未结束的数据单独标明；占比只按已确认的完整日计算。", NoticeTone.INFO),
                footNote = "点应用查看同一周期的趋势与网络构成。",
            ),
            detail = detail,
            explanation = explanation,
            accessPaused = false,
        )
    }

    fun incomplete(): DashboardUiModel = normal().copy(
        summary = UsageSummaryUi(
            title = "本月已记录用量",
            badge = "部分覆盖",
            badgeTone = BadgeTone.WARNING,
            total = amount("5.2", "GB"),
            cellular = amount("1.9", "GB"),
            wifi = amount("3.3", "GB"),
            provisionalLine = null,
            coverageLine = "从 12月31日 14:20 开始记录；此前未知",
            hasProvisional = false,
            knownZero = false,
        ),
        summaryNotice = NoticeUi(
            "本月数据不完整",
            "部分时段尚未闭合，缺失内容不会被当作 0。已观测到的设备用量仍按原值显示。",
            NoticeTone.WARNING,
        ),
        trend = TrendUi(
            title = "每日用量",
            points = listOf(point("起始", 900_000_000, 1_100_000_000, partial = true), point("今日", 1_000_000_000, 2_200_000_000, provisional = true, partial = true)),
            accessibleSummary = "每日用量；起始 1.9 GB（部分覆盖）；今日 3.2 GB（临时、部分覆盖）",
            emptyMessage = null,
        ),
        ranking = RankingUi(
            title = "应用排行",
            statusLabel = "已知部分",
            statusTone = BadgeTone.WARNING,
            rows = rows.take(2).map { it.copy(shareText = null, cellular = amount("0.9", "GB"), wifi = amount("1.4", "GB"), total = amount("2.3", "GB"), provisional = true) } + RankingRowUi(
                stableKey = "special:UNATTRIBUTED",
                subjectId = null,
                kind = SubjectKind.UNATTRIBUTED,
                label = "未归因 / 系统差额",
                initial = "差",
                currentPackageName = null,
                cellular = amount("—", ""),
                wifi = amount("0.6", "GB"),
                total = amount("0.6", "GB"),
                cellularFraction = null,
                wifiFraction = 1f,
                shareText = null,
                canOpenDetail = false,
                reconciliationNote = "这部分暂时无法唯一对应到应用，单独保留，不摊给任何应用。",
                provisional = true,
            ),
            notice = NoticeUi(
                "排行不完整",
                "设备总量与应用明细暂时对不上，明细可能缺少部分流量。设备总量仍按原值保留，不会猜给某个应用；可在“数据说明”查看原因。",
                NoticeTone.WARNING,
            ),
            footNote = "不完整结果不显示占比；未归因和系统差额单列保留。",
        ),
        explanation = explanation.copy(
            coverage = listOf("部分首日：12月31日 14:20 至 12月31日 23:59"),
            gaps = listOf("蜂窝 12月31日 00:00 至 14:20：没有读取权限，系统可能已不可回填"),
            conflicts = listOf("同一批应用明细之和大于设备报告值，存在冲突；没有把差额悄悄截成 0。"),
        ),
    )

    fun content(dashboard: DashboardUiModel, selected: String? = null): TrafficScreenState.Content = TrafficScreenState.Content(
        dashboard = dashboard,
        meta = LedgerMetaUi("primary-ledger", "2026年12月31日 14:20", "Asia/Shanghai", "每 6 小时尝试更新一次（由系统择机执行）"),
        history = listOf(
            HarvestHistoryUi("12月31日 14:20", "前台刷新 · 完成，但部分数据仍不完整", successful = true),
            HarvestHistoryUi("12月31日 14:19", "前台刷新 · 完成", successful = true),
            HarvestHistoryUi("12月31日 14:18", "前台刷新 · 失败", successful = false),
        ),
        accessPaused = selected == "paused",
        refreshing = false,
        refreshError = null,
    )
}
