package dev.trafficlight.app.widget

import dev.trafficlight.ledger.model.BigBytes
import dev.trafficlight.ledger.model.ByteFormatter
import dev.trafficlight.ledger.model.Consistency
import dev.trafficlight.ledger.model.CoverageStatus
import dev.trafficlight.ledger.model.FormattedAmount
import dev.trafficlight.ledger.model.SourceStatus
import dev.trafficlight.ledger.model.WidgetRefreshOutcome
import dev.trafficlight.ledger.model.WidgetSnapshot
import dev.trafficlight.ledger.model.WidgetUsageSnapshot
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

enum class WidgetLayout { COMPACT, WIDE, LARGE }

/** Actual launcher dp decides the layout; provider size is not a hard-coded layout fact. */
object WidgetLayoutPolicy {
    fun classify(widthDp: Float, heightDp: Float): WidgetLayout = when {
        widthDp >= 250f && heightDp >= 240f -> WidgetLayout.LARGE
        widthDp >= 250f -> WidgetLayout.WIDE
        else -> WidgetLayout.COMPACT
    }
}

data class WidgetPresentationModel(
    val layout: WidgetLayout,
    val title: String,
    val total: FormattedAmount,
    val cellular: FormattedAmount,
    val wifi: FormattedAmount,
    val statusLine: String,
    val detailLine: String,
    val hasData: Boolean,
    val spokenSummary: String,
)

/** Pure snapshot-to-screen mapping. It never converts null/unknown into zero. */
object WidgetPresentation {
    fun map(
        snapshot: WidgetSnapshot?,
        nowUtc: Instant,
        widthDp: Float,
        heightDp: Float,
        brandName: String? = null,
    ): WidgetPresentationModel {
        val layout = WidgetLayoutPolicy.classify(widthDp, heightDp)
        val title = widgetTitle(brandName)
        if (snapshot == null) {
            return unknown(layout, title, "等待首次更新", "打开应用以授权或刷新")
        }
        val zone = snapshot.zoneId?.let { runCatching { ZoneId.of(it) }.getOrNull() }
        val today = zone?.let { nowUtc.atZone(it).toLocalDate() }
        val staleDay = snapshot.ledgerDay != null && today != null && snapshot.ledgerDay != today
        if (staleDay) {
            val status = if (snapshot.accessPaused) "已暂停更新" else "等待刷新"
            val detail = if (snapshot.accessPaused) "打开应用重新授权" else "日期已变化"
            return unknown(layout, title, status, detail)
        }

        val total = sumKnown(
            sumKnown(snapshot.cellular.acceptedBytes, snapshot.wifi.acceptedBytes),
            sumKnown(snapshot.cellular.provisionalBytes, snapshot.wifi.provisionalBytes),
        )
        val hasData = total != null ||
            snapshot.cellular.observedBytes != null ||
            snapshot.wifi.observedBytes != null
        val cellular = formatObserved(snapshot.cellular)
        val wifi = formatObserved(snapshot.wifi)
        val totalAmount = formatBytes(total)
        val hasProvisional = snapshot.cellular.hasProvisional || snapshot.wifi.hasProvisional
        val time = time(snapshot.lastSuccessAtUtc ?: snapshot.generatedAtUtc, zone)

        val statusLine: String
        val detailLine: String
        when {
            snapshot.accessPaused && !hasData -> {
                statusLine = "尚未授权"
                detailLine = "打开应用授权"
            }
            snapshot.accessPaused -> {
                statusLine = "已暂停更新"
                detailLine = "上次 $time"
            }
            snapshot.latestAttempt?.outcome == WidgetRefreshOutcome.ERROR && hasData -> {
                statusLine = "更新失败"
                detailLine = "上次 $time"
            }
            snapshot.latestAttempt?.outcome == WidgetRefreshOutcome.ERROR -> {
                statusLine = "更新失败"
                detailLine = "等待首次更新"
            }
            snapshot.latestAttempt?.outcome == WidgetRefreshOutcome.CLOCK_REGRESSION -> {
                statusLine = "时钟异常"
                detailLine = if (hasData) "上次 $time" else "等待首次更新"
            }
            !hasData -> {
                statusLine = "等待首次更新"
                detailLine = if (snapshot.accessPaused) "打开应用授权" else "打开应用以刷新"
            }
            else -> {
                val quality = qualityLabel(snapshot)
                statusLine = when {
                    hasProvisional && quality != null -> "含今日临时 · $quality"
                    hasProvisional -> "含今日临时"
                    quality != null -> quality
                    else -> "今日用量"
                }
                detailLine = "更新于 $time"
            }
        }
        val spoken = "$title ${totalAmount.spokenText}，蜂窝 ${cellular.spokenText}，" +
            "Wi‑Fi ${wifi.spokenText}。$statusLine，$detailLine。点按打开今日总览"
        return WidgetPresentationModel(
            layout = layout,
            title = title,
            total = totalAmount,
            cellular = cellular,
            wifi = wifi,
            statusLine = statusLine,
            detailLine = detailLine,
            hasData = hasData,
            spokenSummary = spoken,
        )
    }

    private fun qualityLabel(snapshot: WidgetSnapshot): String? {
        val qualities = listOf(snapshot.cellular.quality, snapshot.wifi.quality)
        return when {
            qualities.any { it.consistency == Consistency.UID_GREATER_CONFLICT } ||
                qualities.any { it.gapCount > 0 } -> "数据不完整"
            snapshot.firstPartial -> "部分覆盖"
            qualities.any {
                it.sourceStatus == SourceStatus.PARTIAL ||
                    it.coverageStatus != CoverageStatus.REPORTED
            } -> "部分数据"
            else -> null
        }
    }

    private fun unknown(layout: WidgetLayout, title: String, status: String, detail: String): WidgetPresentationModel {
        val unknown = ByteFormatter.format(null)
        return WidgetPresentationModel(
            layout = layout,
            title = title,
            total = unknown,
            cellular = unknown,
            wifi = unknown,
            statusLine = status,
            detailLine = detail,
            hasData = false,
            spokenSummary = "$title 未知，蜂窝未知，Wi‑Fi 未知。$status，$detail。点按打开今日总览",
        )
    }

    private fun widgetTitle(brandName: String?): String =
        brandName?.takeIf { it.isNotBlank() }?.let { "$it · 今日流量" } ?: "今日流量"

    private fun formatObserved(usage: WidgetUsageSnapshot): FormattedAmount =
        ByteFormatter.format(usage.observedBytes?.totalBytes)

    private fun formatBytes(bytes: BigBytes?): FormattedAmount = ByteFormatter.format(bytes?.totalBytes)

    private fun sumKnown(first: BigBytes?, second: BigBytes?): BigBytes? = when {
        first != null && second != null -> first + second
        first != null -> first
        second != null -> second
        else -> null
    }

    private fun time(instant: Instant, zone: ZoneId?): String =
        instant.atZone(zone ?: ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("HH:mm"))
}
