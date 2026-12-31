package dev.trafficlight.app.domain

import dev.trafficlight.ledger.model.AppDetail
import dev.trafficlight.ledger.model.BigBytes
import dev.trafficlight.ledger.model.ByteFormatter
import dev.trafficlight.ledger.model.CoverageGap
import dev.trafficlight.ledger.model.CoverageStatus
import dev.trafficlight.ledger.model.CoverageWindowSource
import dev.trafficlight.ledger.model.Consistency
import dev.trafficlight.ledger.model.DataQuality
import dev.trafficlight.ledger.model.LedgerMeta
import dev.trafficlight.ledger.model.PeriodWindow
import dev.trafficlight.ledger.model.FormattedAmount
import dev.trafficlight.ledger.model.RangeKind
import dev.trafficlight.ledger.model.RankRow
import dev.trafficlight.ledger.model.RankingResult
import dev.trafficlight.ledger.model.SourceStatus
import dev.trafficlight.ledger.model.SubjectId
import dev.trafficlight.ledger.model.SubjectKind
import dev.trafficlight.ledger.model.TrafficOverview
import dev.trafficlight.ledger.model.TrafficQualitySemantics
import dev.trafficlight.ledger.model.TrendGrain
import dev.trafficlight.ledger.model.TrendPoint
import dev.trafficlight.ledger.model.TrendSeries
import dev.trafficlight.ledger.model.UsageSlice
import java.math.BigDecimal
import java.math.BigInteger
import java.math.RoundingMode
import java.time.Instant
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

data class SubjectPresentation(
    val label: String? = null,
    /** Only a package currently installed for the foreground Android user. Never historical icon content. */
    val currentPackageName: String? = null,
)

enum class BadgeTone { PRIMARY, SECONDARY, WARNING, NEUTRAL }
enum class NoticeTone { INFO, WARNING, ERROR }

data class NoticeUi(val title: String, val message: String, val tone: NoticeTone, val actionLabel: String? = null)

data class UsageSummaryUi(
    val title: String,
    val badge: String,
    val badgeTone: BadgeTone,
    val total: FormattedAmount,
    val cellular: FormattedAmount,
    val wifi: FormattedAmount,
    val provisionalLine: String?,
    val coverageLine: String?,
    val hasProvisional: Boolean,
    val knownZero: Boolean,
)

data class TrendPointUi(
    val label: String,
    val spokenLabel: String,
    val cellularBytes: BigInteger?,
    val wifiBytes: BigInteger?,
    val provisional: Boolean,
    val firstPartial: Boolean,
) {
    val knownTotal: BigInteger?
        get() = when {
            cellularBytes != null && wifiBytes != null -> cellularBytes + wifiBytes
            cellularBytes != null -> cellularBytes
            wifiBytes != null -> wifiBytes
            else -> null
        }
}

data class TrendUi(
    val title: String,
    val points: List<TrendPointUi>,
    val accessibleSummary: String,
    val emptyMessage: String?,
)

data class RankingRowUi(
    val stableKey: String,
    val subjectId: String?,
    val kind: SubjectKind,
    val label: String,
    val initial: String,
    val currentPackageName: String?,
    val cellular: FormattedAmount,
    val wifi: FormattedAmount,
    val total: FormattedAmount,
    val cellularFraction: Float?,
    val wifiFraction: Float?,
    val shareText: String?,
    val canOpenDetail: Boolean,
    val reconciliationNote: String?,
    val provisional: Boolean,
)

data class RankingUi(
    val title: String,
    val statusLabel: String,
    val statusTone: BadgeTone,
    val rows: List<RankingRowUi>,
    val notice: NoticeUi?,
    val footNote: String,
)

data class NetworkCompositionUi(
    val cellular: FormattedAmount,
    val wifi: FormattedAmount,
    val cellularFraction: Float?,
    val wifiFraction: Float?,
    val summary: String,
    val accessibleSummary: String,
)

data class AppDetailUi(
    val subjectId: String,
    val label: String,
    val initial: String,
    val currentPackageName: String?,
    val periodLabel: String,
    val summary: UsageSummaryUi,
    val trend: TrendUi,
    val composition: NetworkCompositionUi,
)

data class DataExplanationUi(
    val sources: List<String>,
    val coverage: List<String>,
    val gaps: List<String>,
    val conflicts: List<String>,
    val safeNote: String,
)

data class PeriodUi(
    val rangeLabel: String,
    val headline: String,
    val canGoPrevious: Boolean,
    val canGoNext: Boolean,
)

data class DashboardUiModel(
    val period: PeriodUi,
    val summary: UsageSummaryUi,
    val summaryNotice: NoticeUi?,
    val trend: TrendUi,
    val ranking: RankingUi,
    val detail: AppDetailUi?,
    val explanation: DataExplanationUi,
    val accessPaused: Boolean,
)

/** Pure mapping from ledger facts to presentable values and honest labels. */
object TrafficPresentationMapper {
    fun map(
        meta: LedgerMeta,
        overview: TrafficOverview,
        trend: TrendSeries,
        ranking: RankingResult,
        detail: AppDetail?,
        presentations: Map<SubjectId, SubjectPresentation>,
        accessPaused: Boolean,
    ): DashboardUiModel {
        val window = overview.period
        val range = rangeName(window.kind)
        val firstPartial = isFirstPartial(meta, window, listOf(overview.cellular.quality, overview.wifi.quality))
        val partial = firstPartial ||
            overview.cellular.quality.isPartialOrOpen() ||
            overview.wifi.quality.isPartialOrOpen() ||
            overview.cellular.quality.gapCount > 0 ||
            overview.wifi.quality.gapCount > 0 ||
            overview.cellular.quality.consistency == Consistency.UID_GREATER_CONFLICT ||
            overview.wifi.quality.consistency == Consistency.UID_GREATER_CONFLICT
        val acceptedParts = combinedParts(overview, provisional = false)
        val provisionalParts = combinedParts(overview, provisional = true)
        val totalBytes = sumKnown(acceptedParts, provisionalParts)
        val hasProvisional = provisionalParts != null
        val noAccepted = acceptedParts == null
        val paused = accessPaused || overview.cellular.quality.sourceStatus == SourceStatus.DENIED ||
            overview.wifi.quality.sourceStatus == SourceStatus.DENIED
        val error = !paused && (overview.cellular.quality.sourceStatus == SourceStatus.ERROR ||
            overview.wifi.quality.sourceStatus == SourceStatus.ERROR)
        val badgeTone = when {
            paused || error -> BadgeTone.NEUTRAL
            partial -> BadgeTone.WARNING
            noAccepted && hasProvisional -> BadgeTone.SECONDARY
            else -> BadgeTone.PRIMARY
        }
        val badge = when {
            paused -> "上次记录"
            error -> if (totalBytes == null) "暂无记录" else "已保留用量"
            totalBytes == null -> "暂无记录"
            partial -> "部分覆盖"
            noAccepted && hasProvisional -> "今日临时"
            else -> "完整设备口径"
        }
        val provisionalBytes = provisionalParts
        val provisionalLine = if (hasProvisional) {
            val prefix = if (noAccepted) "今日临时" else "含今日临时"
            "$prefix ${ByteFormatter.format(provisionalBytes.totalBytes).fullText} · 截至 ${time(window.asOfUtc, window, "HH:mm")}"
        } else null
        val coverageLine = if (firstPartial) {
            "从 ${monthDayTime(meta.enabledAtUtc, meta.zoneId)} 开始记录；此前未知"
        } else null
        val summary = UsageSummaryUi(
            title = when {
                totalBytes == null -> "$range 设备用量".replace(" ", "")
                partial -> "$range 已记录用量".replace(" ", "")
                else -> "$range 设备用量".replace(" ", "")
            },
            badge = badge,
            badgeTone = badgeTone,
            total = ByteFormatter.format(totalBytes?.totalBytes),
            cellular = aTransport(overview.cellular),
            wifi = aTransport(overview.wifi),
            provisionalLine = provisionalLine,
            coverageLine = coverageLine,
            hasProvisional = hasProvisional,
            knownZero = totalBytes != null && totalBytes.totalBytes == BigInteger.ZERO,
        )
        val summaryNotice = summaryNotice(
            range = range,
            paused = paused,
            error = error,
            partial = partial,
            noAccepted = noAccepted,
            hasProvisional = hasProvisional,
            ranking = ranking,
            quality = overview.cellular.quality.merge(overview.wifi.quality),
        )
        val rankingUi = rankingUi(ranking, presentations, paused)
        val detailUi = detail?.let {
            detailUi(it, meta, overview, presentations, paused, firstPartial, partial)
        }
        return DashboardUiModel(
            period = periodUi(window),
            summary = summary,
            summaryNotice = summaryNotice,
            trend = trendUi(trend, subject = null, window = window),
            ranking = rankingUi,
            detail = detailUi,
            explanation = explanation(meta, overview, ranking, accessPaused = paused),
            accessPaused = paused,
        )
    }

    private fun summaryNotice(
        range: String,
        paused: Boolean,
        error: Boolean,
        partial: Boolean,
        noAccepted: Boolean,
        hasProvisional: Boolean,
        ranking: RankingResult,
        quality: DataQuality,
    ): NoticeUi? = when {
        paused -> NoticeUi(
            title = "更新已暂停",
            message = "用量访问已撤回；已记录的数据仍可查看，重新授权后会继续更新。",
            tone = NoticeTone.WARNING,
            actionLabel = "重新授权",
        )
        error -> NoticeUi(
            title = "暂时无法更新",
            message = "本次更新没有成功，已保留上次记录的数据；可以稍后重试。",
            tone = NoticeTone.ERROR,
            actionLabel = "重试",
        )
        noAccepted && hasProvisional -> NoticeUi(
            title = "${range}数据尚在记录",
            message = "当前只有临时观测值，尚未形成完整日；不会把临时值当作已确认数据。",
            tone = NoticeTone.INFO,
        )
        partial || quality.gapCount > 0 || quality.consistency == Consistency.UID_GREATER_CONFLICT || !ranking.rankingComplete -> NoticeUi(
            title = "${range}数据不完整",
            message = "部分时段尚未闭合，缺失内容不会被当作 0。已观测到的设备用量仍按原值显示。",
            tone = NoticeTone.WARNING,
        )
        else -> null
    }

    private fun aTransport(slice: UsageSlice): FormattedAmount =
        ByteFormatter.format(sumKnown(slice.acceptedBytes, slice.provisionalBytes)?.totalBytes)

    private fun combinedParts(overview: TrafficOverview, provisional: Boolean): BigBytes? = sumBigBytes(
        listOf(
            if (provisional) overview.cellular.provisionalBytes else overview.cellular.acceptedBytes,
            if (provisional) overview.wifi.provisionalBytes else overview.wifi.acceptedBytes,
        ),
    )

    private fun sumBigBytes(values: List<BigBytes?>): BigBytes? {
        val known = values.filterNotNull()
        return if (known.isEmpty()) null else known.drop(1).fold(known.first()) { sum, value -> sum + value }
    }

    private fun sumKnown(first: BigBytes?, second: BigBytes?): BigBytes? = sumBigBytes(listOf(first, second))

    private fun DataQuality.isPartialOrOpen(): Boolean =
        with(TrafficQualitySemantics) { isPartialOrOpen() }

    private fun DataQuality.merge(other: DataQuality): DataQuality = TrafficQualitySemantics.merge(this, other)

    private fun isFirstPartial(meta: LedgerMeta, window: PeriodWindow, qualities: List<DataQuality>): Boolean =
        TrafficQualitySemantics.isFirstPartial(meta, window, qualities)

    private fun rankingUi(
        ranking: RankingResult,
        presentations: Map<SubjectId, SubjectPresentation>,
        paused: Boolean,
    ): RankingUi {
        val showShares = ranking.rankingComplete
        val rows = ranking.rows.map { row ->
            val id = row.subject.subjectId
            val app = row.subject.kind == SubjectKind.APPLICATION
            val presentation = id?.let(presentations::get)
            val label = when {
                app -> presentation?.label?.takeIf { it.isNotBlank() } ?: "未知应用"
                else -> specialLabel(row.subject.kind)
            }
            val cellBytes = sumKnown(row.acceptedCellular, row.provisionalCellular)
            val wifiBytes = sumKnown(row.acceptedWifi, row.provisionalWifi)
            val totalBytes = sumKnown(cellBytes, wifiBytes)
            val rowTotalForBar = totalBytes?.totalBytes ?: BigInteger.ZERO
            val denominator = rowTotalForBar.toDouble()
            val rowProvisional = row.provisionalCellular != null || row.provisionalWifi != null
            val acceptedRow = sumKnown(row.acceptedCellular, row.acceptedWifi)
            val share = if (showShares && !rowProvisional && acceptedRow != null) row.shareOfAcceptedDevice else null
            RankingRowUi(
                stableKey = if (app) "app:${id?.value.orEmpty()}" else "special:${row.subject.kind.name}",
                subjectId = id?.value,
                kind = row.subject.kind,
                label = label,
                initial = stableInitial(label),
                currentPackageName = presentation?.currentPackageName,
                cellular = ByteFormatter.format(cellBytes?.totalBytes),
                wifi = ByteFormatter.format(wifiBytes?.totalBytes),
                total = ByteFormatter.format(totalBytes?.totalBytes),
                cellularFraction = if (denominator > 0.0 && cellBytes != null) (cellBytes.totalBytes.toDouble() / denominator).toFloat() else null,
                wifiFraction = if (denominator > 0.0 && wifiBytes != null) (wifiBytes.totalBytes.toDouble() / denominator).toFloat() else null,
                shareText = share?.let { formatShare(it) },
                canOpenDetail = app && id != null,
                reconciliationNote = reconciliationNote(row.subject.kind),
                provisional = rowProvisional,
            )
        }
        val notice = when {
            ranking.rankingComplete -> if (rows.any { it.provisional }) NoticeUi(
                title = "含今日临时",
                message = "今日尚未结束的数据单独标明；占比只按已确认的完整日计算。",
                tone = NoticeTone.INFO,
            ) else null
            ranking.quality.hasProvisionalValue && ranking.rows.all { it.acceptedCellular == null && it.acceptedWifi == null } -> NoticeUi(
                title = "排行仅含今日临时值",
                message = "当前还没有完整的已确认日，明细不显示占比，也不会把临时值当作完整排行。",
                tone = NoticeTone.INFO,
            )
            ranking.rows.isEmpty() -> NoticeUi(
                title = "暂无已确认排行",
                message = "没有证据的部分保持未知，不会填成 0，也不会按比例猜给某个应用。",
                tone = NoticeTone.INFO,
            )
            else -> NoticeUi(
                title = "排行不完整",
                message = "设备总量与应用明细暂时对不上，明细可能缺少部分流量。设备总量仍按原值保留，不会猜给某个应用；可在“数据说明”查看原因。",
                tone = NoticeTone.WARNING,
            )
        }
        return RankingUi(
            title = "应用排行",
            statusLabel = when {
                paused && ranking.rankingComplete -> "上次完整结果"
                ranking.rankingComplete -> "完整设备口径"
                else -> "已知部分"
            },
            statusTone = if (ranking.rankingComplete) BadgeTone.SECONDARY else BadgeTone.WARNING,
            rows = rows,
            notice = notice,
            footNote = if (ranking.rankingComplete) "点应用查看同一周期的趋势与网络构成。"
            else "不完整结果不显示占比；未归因和系统差额单列保留。",
        )
    }

    private fun detailUi(
        detail: AppDetail,
        meta: LedgerMeta,
        overview: TrafficOverview,
        presentations: Map<SubjectId, SubjectPresentation>,
        paused: Boolean,
        firstPartial: Boolean,
        partial: Boolean,
    ): AppDetailUi {
        val presentation = presentations[detail.subjectId]
        val label = detail.presentation.label?.takeIf { it.isNotBlank() } ?: presentation?.label ?: "未知应用"
        val cellSlice = detail.composition.firstOrNull { it.transport == dev.trafficlight.ledger.model.Transport.CELLULAR }
        val wifiSlice = detail.composition.firstOrNull { it.transport == dev.trafficlight.ledger.model.Transport.WIFI }
        val cell = ByteFormatter.format(sumKnown(cellSlice?.acceptedBytes, cellSlice?.provisionalBytes)?.totalBytes)
        val wifi = ByteFormatter.format(sumKnown(wifiSlice?.acceptedBytes, wifiSlice?.provisionalBytes)?.totalBytes)
        val total = ByteFormatter.format(sumKnown(detail.total.acceptedBytes, detail.total.provisionalBytes)?.totalBytes)
        val hasAccepted = detail.total.acceptedBytes != null
        val hasProvisional = detail.total.provisionalBytes != null
        val firstWindow = detail.trend.points.firstOrNull()?.let { it.cellular.quality.coverage.partialWindows.isNotEmpty() || it.wifi.quality.coverage.isPartial } ?: false
        val effectivePartial = firstPartial || partial || firstWindow || detail.quality.sourceStatus == SourceStatus.PARTIAL ||
            detail.quality.coverageStatus != CoverageStatus.REPORTED || detail.quality.coverage.isPartial
        val badge = when {
            paused -> "上次记录"
            effectivePartial -> "部分覆盖"
            hasProvisional && hasAccepted -> "含今日临时"
            hasProvisional -> "今日临时"
            total.fullText == "未知" -> "暂无记录"
            else -> "已记录用量"
        }
        val cellBytes = sumKnown(cellSlice?.acceptedBytes, cellSlice?.provisionalBytes)
        val wifiBytes = sumKnown(wifiSlice?.acceptedBytes, wifiSlice?.provisionalBytes)
        val composition = composition(cellBytes, wifiBytes, cell, wifi)
        val provisionalLine = if (hasProvisional) {
            val prefix = if (hasAccepted) "含今日临时" else "今日临时"
            "$prefix ${ByteFormatter.format(detail.total.provisionalBytes?.totalBytes).fullText} · 截至 ${time(overview.period.asOfUtc, overview.period, "HH:mm")}"
        } else null
        val range = rangeName(overview.period.kind)
        return AppDetailUi(
            subjectId = detail.subjectId.value,
            label = label,
            initial = stableInitial(label),
            currentPackageName = presentation?.currentPackageName,
            periodLabel = overview.period.displayPeriod(),
            summary = UsageSummaryUi(
                title = "${range}用量 · 与左栏同周期",
                badge = badge,
                badgeTone = if (effectivePartial) BadgeTone.WARNING else if (hasProvisional) BadgeTone.SECONDARY else BadgeTone.PRIMARY,
                total = total,
                cellular = cell,
                wifi = wifi,
                provisionalLine = provisionalLine,
                coverageLine = if (firstPartial) "从 ${monthDayTime(meta.enabledAtUtc, meta.zoneId)} 开始记录；此前未知" else null,
                hasProvisional = hasProvisional,
                knownZero = total.fullText == "0 B",
            ),
            trend = trendUi(detail.trend, subject = label, window = overview.period),
            composition = composition,
        )
    }

    private fun composition(
        cellBytes: BigBytes?,
        wifiBytes: BigBytes?,
        cell: FormattedAmount,
        wifi: FormattedAmount,
    ): NetworkCompositionUi {
        val cellTotal = cellBytes?.totalBytes
        val wifiTotal = wifiBytes?.totalBytes
        val knownTotal = sumKnown(cellBytes, wifiBytes)?.totalBytes
        val sharesAvailable = cellTotal != null && wifiTotal != null && knownTotal != null && knownTotal.signum() > 0
        val cellShare: Double? = if (cellTotal != null && wifiTotal != null && knownTotal != null && knownTotal.signum() > 0) cellTotal.toDouble() / knownTotal.toDouble() else null
        val wifiShare: Double? = if (cellTotal != null && wifiTotal != null && knownTotal != null && knownTotal.signum() > 0) wifiTotal.toDouble() / knownTotal.toDouble() else null
        val summary = if (cellShare != null && wifiShare != null) {
            "蜂窝 ${formatShare(BigDecimal(cellShare))} · Wi‑Fi ${formatShare(BigDecimal(wifiShare))}"
        } else {
            "蜂窝 ${cell.fullText} · Wi‑Fi ${wifi.fullText}"
        }
        val spoken = if (cellShare != null && wifiShare != null) {
            "网络构成，蜂窝 ${formatShare(BigDecimal(cellShare))}，${cell.spokenText}；Wi‑Fi ${formatShare(BigDecimal(wifiShare))}，${wifi.spokenText}"
        } else "网络构成，蜂窝 ${cell.spokenText}，Wi‑Fi ${wifi.spokenText}"
        return NetworkCompositionUi(cell, wifi, cellShare?.toFloat(), wifiShare?.toFloat(), summary, spoken)
    }

    private fun trendUi(trend: TrendSeries, subject: String?, window: PeriodWindow): TrendUi {
        val title = when (trend.grain) {
            TrendGrain.HOUR -> "每小时用量"
            TrendGrain.DAY -> if (subject == null) "每日用量" else "每日变化"
            TrendGrain.MONTH -> if (subject == null) "每月用量" else "每月变化"
        }
        val points = trend.points.map { point ->
            val provisional = point.cellular.quality.hasProvisionalValue || point.wifi.quality.hasProvisionalValue ||
                point.cellular.provisionalBytes != null || point.wifi.provisionalBytes != null
            val partial = point.cellular.quality.coverage.isPartial || point.wifi.quality.coverage.isPartial
            TrendPointUi(
                label = trendLabel(point, trend.grain, window, provisional),
                spokenLabel = spokenTrendLabel(point.startUtc, trend.grain, window),
                cellularBytes = sumKnown(point.cellular.acceptedBytes, point.cellular.provisionalBytes)?.totalBytes,
                wifiBytes = sumKnown(point.wifi.acceptedBytes, point.wifi.provisionalBytes)?.totalBytes,
                provisional = provisional,
                firstPartial = partial,
            )
        }
        val summary = buildString {
            append(title)
            if (subject != null) append("，应用：$subject")
            if (points.isEmpty()) {
                append("，暂无可用趋势")
            } else {
                points.forEach { point ->
                    val total = ByteFormatter.format(point.knownTotal).spokenText
                    val markers = listOfNotNull(
                        "临时".takeIf { point.provisional },
                        "部分覆盖".takeIf { point.firstPartial },
                    ).joinToString("、")
                    append("；${point.spokenLabel} $total")
                    if (markers.isNotEmpty()) append("（$markers）")
                }
            }
        }
        val empty = when {
            points.isEmpty() && !trend.finerTrendAvailable && trend.grain != TrendGrain.HOUR ->
                "这个周期还没有可绘制的观测值；无证据的时段保持未知。"
            points.isEmpty() -> "这个周期还没有可绘制的观测值；无证据的时段保持未知。"
            else -> null
        }
        return TrendUi(title, points, summary, empty)
    }

    private fun trendLabel(point: TrendPoint, grain: TrendGrain, window: PeriodWindow, provisional: Boolean): String =
        when (grain) {
            TrendGrain.HOUR -> point.startUtc.atZone(window.zoneId).format(DateTimeFormatter.ofPattern("HH:mm"))
            TrendGrain.DAY -> {
                val date = point.startUtc.atZone(window.zoneId).toLocalDate()
                if (provisional && date == window.asOfUtc.atZone(window.zoneId).toLocalDate()) "今日" else "${date.dayOfMonth}日"
            }
            TrendGrain.MONTH -> "${point.startUtc.atZone(window.zoneId).monthValue}月"
        }

    private fun spokenTrendLabel(start: Instant, grain: TrendGrain, window: PeriodWindow): String =
        when (grain) {
            TrendGrain.HOUR -> start.atZone(window.zoneId).format(DateTimeFormatter.ofPattern("M月d日 HH:mm"))
            TrendGrain.DAY -> start.atZone(window.zoneId).format(DateTimeFormatter.ofPattern("M月d日"))
            TrendGrain.MONTH -> start.atZone(window.zoneId).format(DateTimeFormatter.ofPattern("yyyy年M月"))
        }

    private fun explanation(
        meta: LedgerMeta,
        overview: TrafficOverview,
        ranking: RankingResult,
        accessPaused: Boolean,
    ): DataExplanationUi {
        val window = overview.period
        val qualities = listOf(overview.cellular.quality, overview.wifi.quality)
        val sources = listOf(
            "来源：Android NetworkStats，只读取蜂窝与 Wi‑Fi 的本机汇总。",
            "蜂窝：${sourceText(overview.cellular.quality.sourceStatus)}；Wi‑Fi：${sourceText(overview.wifi.quality.sourceStatus)}。",
            "对账：${consistencyText(overview.cellular.quality.consistency)}；排行整体：${if (ranking.rankingComplete) "可以闭合" else "不完整"}。",
        )
        val coverageWindows = qualities.flatMap { it.coverage.windows }.distinct().sortedBy { it.nominalStartUtc }
        val coverage = if (coverageWindows.isEmpty()) {
            listOf("没有可展示的覆盖记录；未知不等于 0。")
        } else {
            coverageWindows.take(12).map { item ->
                val kind = when {
                    item.source == CoverageWindowSource.TRACKING_START || item.source == CoverageWindowSource.OPEN_TRACKING -> "部分首日"
                    item.isPartial -> "部分覆盖"
                    else -> "完整自然周期"
                }
                "$kind：${dateTime(item.coverageStartUtc, meta.zoneId)} 至 ${dateTime(item.coverageEndUtcExclusive, meta.zoneId)}"
            }
        }
        val gaps = overview.gaps.distinctBy { it.gapId.value }.sortedBy { it.startUtc }.take(12).map { gap ->
            val recover = if (gap.mayBeRecoveredBySystem) "系统可能仍可补回" else "系统可能已不可回填"
            "${transportText(gap.transport)} ${dateTime(gap.startUtc, meta.zoneId)} 至 ${dateTime(gap.endUtcExclusive, meta.zoneId)}：${gapReason(gap)}（$recover）"
        }.ifEmpty { listOf("当前周期没有已记录的覆盖缺口。") }
        val conflicts = buildList {
            if (qualities.any { it.consistency == Consistency.UID_GREATER_CONFLICT }) {
                add("同一批应用明细之和大于设备报告值，存在冲突；没有把差额悄悄截成 0。")
            }
            if (qualities.any { it.consistency == Consistency.DEVICE_GREATER }) {
                add("设备报告值大于可唯一归因的应用明细；不足部分保留为未归因差额，不猜给应用。")
            }
            if (qualities.any { it.consistency == Consistency.NOT_ASSESSABLE }) {
                add("部分批次缺少同一侧的设备或应用明细，暂时无法对账。")
            }
            if (!ranking.rankingComplete && isEmpty()) {
                add("当前周期没有完整的已确认数据，排行只显示已知部分并隐藏占比。")
            }
            if (accessPaused) add("用量访问已撤回：展示的是上次成功记录，不是新的 0 或实时值。")
        }.ifEmpty { listOf("已确认数据的设备总量与应用明细没有记录到冲突。") }
        return DataExplanationUi(
            sources = sources,
            coverage = coverage,
            gaps = gaps,
            conflicts = conflicts,
            safeNote = "这里显示的是本机系统观测值，不保证与运营商账单逐字节一致；缺口和临时值不会被补成完整事实。",
        )
    }

    private fun sourceText(status: SourceStatus): String = when (status) {
        SourceStatus.OK -> "读取正常"
        SourceStatus.DENIED -> "权限不可用"
        SourceStatus.ERROR -> "读取失败"
        SourceStatus.PARTIAL -> "仅部分成功"
        SourceStatus.UNKNOWN -> "暂无证据"
    }

    private fun consistencyText(value: Consistency): String = when (value) {
        Consistency.MATCHED -> "设备总量与应用明细一致"
        Consistency.DEVICE_GREATER -> "设备总量更高，正差额单列"
        Consistency.UID_GREATER_CONFLICT -> "应用明细高于设备总量，存在冲突"
        Consistency.NOT_ASSESSABLE -> "部分数据无法对账"
    }

    private fun gapReason(gap: CoverageGap): String = when {
        gap.reason.contains("denied", ignoreCase = true) -> "没有读取权限"
        gap.reason.contains("clock", ignoreCase = true) -> "设备时钟发生倒退，未把旧值当新值"
        gap.reason.contains("error", ignoreCase = true) -> "系统读取失败"
        gap.reason.contains("empty", ignoreCase = true) || gap.reason.contains("backfill", ignoreCase = true) -> "可回填范围没有更多观测"
        else -> "系统没有提供这段观测"
    }

    private fun reconciliationNote(kind: SubjectKind): String? = when (kind) {
        SubjectKind.UNATTRIBUTED -> "这部分暂时无法唯一对应到应用，单独保留，不摊给任何应用。"
        SubjectKind.OTHER_USER -> "属于其他 Android 用户，不能当作当前用户的应用明细。"
        SubjectKind.SHARED_OR_UNRESOLVED -> "多个身份共用或无法唯一识别，单独保留，不猜给某个应用。"
        SubjectKind.SYSTEM_OR_SPECIAL -> "系统或特殊类别的用量，单独列出，不伪造普通应用详情。"
        else -> null
    }

    private fun specialLabel(kind: SubjectKind): String = when (kind) {
        SubjectKind.HOTSPOT -> "热点共享"
        SubjectKind.OTHER_USER -> "其他用户"
        SubjectKind.UNATTRIBUTED -> "未归因 / 系统差额"
        SubjectKind.SYSTEM_OR_SPECIAL -> "系统 / 特殊用量"
        SubjectKind.SHARED_OR_UNRESOLVED -> "共享 UID / 无法唯一识别"
        SubjectKind.APPLICATION -> "未知应用"
    }

    private fun stableInitial(label: String): String {
        if (label.isBlank()) return "?"
        val first = label.firstOrNull { !it.isWhitespace() } ?: return "?"
        return first.toString().uppercase(Locale.ROOT)
    }

    private fun formatShare(value: BigDecimal): String =
        value.multiply(BigDecimal(100)).setScale(0, RoundingMode.HALF_UP).toPlainString() + "%"

    private fun rangeName(kind: RangeKind): String = when (kind) {
        RangeKind.DAY -> "今日"
        RangeKind.WEEK -> "本周"
        RangeKind.MONTH -> "本月"
        RangeKind.YEAR -> "本年"
        RangeKind.ALL -> "全部"
    }

    private fun periodUi(window: PeriodWindow): PeriodUi {
        val headline = when (window.kind) {
            RangeKind.DAY -> {
                val date = window.anchorLocalDate
                val base = "${date.monthValue}月${date.dayOfMonth}日"
                if (window.isCurrent) "$base · 今日" else base
            }
            RangeKind.WEEK -> {
                val end = window.anchorLocalDate.plusDays(6)
                val base = "${window.anchorLocalDate.monthValue}月${window.anchorLocalDate.dayOfMonth}日 – ${end.monthValue}月${end.dayOfMonth}日"
                if (window.isCurrent) "$base · 本周" else base
            }
            RangeKind.MONTH -> {
                val base = "${window.anchorLocalDate.year}年${window.anchorLocalDate.monthValue}月"
                if (window.isCurrent) "$base · 本月" else base
            }
            RangeKind.YEAR -> {
                val base = "${window.anchorLocalDate.year}年"
                if (window.isCurrent) "$base · 本年" else base
            }
            RangeKind.ALL -> "全部历史 · 自开始记录"
        }
        return PeriodUi(
            rangeLabel = tabLabel(window.kind),
            headline = headline,
            canGoPrevious = window.kind != RangeKind.ALL,
            canGoNext = window.kind != RangeKind.ALL && !window.isCurrent,
        )
    }

    private fun tabLabel(kind: RangeKind): String = when (kind) {
        RangeKind.DAY -> "日"
        RangeKind.WEEK -> "周"
        RangeKind.MONTH -> "月"
        RangeKind.YEAR -> "年"
        RangeKind.ALL -> "全部"
    }

    private fun PeriodWindow.displayPeriod(): String = periodUi(this).headline

    private fun time(instant: Instant, window: PeriodWindow, pattern: String): String =
        instant.atZone(window.zoneId).format(DateTimeFormatter.ofPattern(pattern))

    private fun monthDayTime(instant: Instant, zone: java.time.ZoneId): String =
        instant.atZone(zone).format(DateTimeFormatter.ofPattern("M月d日 HH:mm"))

    private fun dateTime(instant: Instant, zone: java.time.ZoneId): String =
        instant.atZone(zone).format(DateTimeFormatter.ofPattern("M月d日 HH:mm"))

    private fun transportText(transport: dev.trafficlight.ledger.model.Transport): String = when (transport) {
        dev.trafficlight.ledger.model.Transport.CELLULAR -> "蜂窝"
        dev.trafficlight.ledger.model.Transport.WIFI -> "Wi‑Fi"
    }
}
