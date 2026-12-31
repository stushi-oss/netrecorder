package dev.trafficlight.app.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredHeight
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.trafficlight.app.domain.BadgeTone
import dev.trafficlight.app.domain.NoticeTone
import dev.trafficlight.app.domain.NoticeUi
import dev.trafficlight.app.domain.RankingRowUi
import dev.trafficlight.app.domain.RankingUi
import dev.trafficlight.app.domain.UsageSummaryUi
import dev.trafficlight.app.domain.TrendPointUi
import dev.trafficlight.app.domain.TrendUi
import dev.trafficlight.ledger.model.RangeKind
import dev.trafficlight.ledger.model.SubjectKind
import dev.trafficlight.app.platform.AppIconBadge
import dev.trafficlight.app.platform.AppIconResolver
import java.math.BigInteger
import kotlin.math.max

private val CardShape = RoundedCornerShape(22.dp)
private val InnerShape = RoundedCornerShape(15.dp)

@Composable
fun TrafficTopBar(title: String, onSettings: () -> Unit, modifier: Modifier = Modifier) {
    Row(
        modifier = modifier.fillMaxWidth().heightIn(min = 56.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.ExtraBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f).padding(end = 12.dp).semantics { heading() },
        )
        Surface(shape = CircleShape, color = MaterialTheme.colorScheme.surfaceVariant) {
            IconButton(onClick = onSettings, modifier = Modifier.size(48.dp)) {
                Text("⚙", fontSize = 22.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
fun PeriodTabs(selected: RangeKind, onSelected: (RangeKind) -> Unit, modifier: Modifier = Modifier) {
    val entries = listOf(
        RangeKind.DAY to "日",
        RangeKind.WEEK to "周",
        RangeKind.MONTH to "月",
        RangeKind.YEAR to "年",
        RangeKind.ALL to "全部",
    )
    Surface(
        modifier = modifier.fillMaxWidth().selectableGroup().semantics { contentDescription = "时间范围" },
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
    ) {
        Row(Modifier.padding(4.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            entries.forEach { (kind, label) ->
                val active = kind == selected
                val animatedBackground by animateColorAsState(
                    targetValue = if (active) MaterialTheme.colorScheme.primary else Color.Transparent,
                    animationSpec = if (LocalMotionEnabled.current) tween(160) else snap(),
                    label = "range selection",
                )
                Box(
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp).clip(RoundedCornerShape(14.dp))
                        .background(animatedBackground)
                        .selectable(selected = active, role = Role.Tab, onClick = { onSelected(kind) }),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        label,
                        color = if (active) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold,
                    )
                }
            }
        }
    }
}

@Composable
fun PeriodNavigator(headline: String, canPrevious: Boolean, canNext: Boolean, onPrevious: () -> Unit, onNext: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        IconButton(onClick = onPrevious, enabled = canPrevious, modifier = Modifier.size(48.dp)) {
            Text("‹", fontSize = 28.sp, color = if (canPrevious) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.outlineVariant)
        }
        Text(
            headline,
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        IconButton(onClick = onNext, enabled = canNext, modifier = Modifier.size(48.dp)) {
            Text("›", fontSize = 28.sp, color = if (canNext) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.outlineVariant)
        }
    }
}

@Composable
fun QualityBadge(label: String, tone: BadgeTone, modifier: Modifier = Modifier) {
    val colors = LocalTrafficDataColors.current
    val background = when (tone) {
        BadgeTone.PRIMARY -> MaterialTheme.colorScheme.primary
        BadgeTone.SECONDARY -> MaterialTheme.colorScheme.secondaryContainer
        BadgeTone.WARNING -> colors.warningContainer
        BadgeTone.NEUTRAL -> MaterialTheme.colorScheme.surfaceVariant
    }
    val foreground = when (tone) {
        BadgeTone.PRIMARY -> MaterialTheme.colorScheme.onPrimary
        BadgeTone.SECONDARY -> MaterialTheme.colorScheme.onSecondaryContainer
        BadgeTone.WARNING -> colors.onWarningContainer
        BadgeTone.NEUTRAL -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    Surface(modifier = modifier, shape = CircleShape, color = background) {
        Text(label, color = foreground, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp))
    }
}

@Composable
fun SummaryCard(summary: UsageSummaryUi, modifier: Modifier = Modifier, detail: Boolean = false) {
    val mutedSurface = summary.badgeTone == BadgeTone.WARNING || summary.badgeTone == BadgeTone.NEUTRAL
    val container = if (mutedSurface) MaterialTheme.colorScheme.surface else MaterialTheme.colorScheme.primaryContainer
    val foreground = if (mutedSurface) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onPrimaryContainer
    Surface(
        modifier = modifier.fillMaxWidth().semantics { contentDescription = summaryAccessible(summary) },
        shape = CardShape,
        color = container,
        border = if (mutedSurface) BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant) else null,
    ) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                Text(summary.title, color = foreground.copy(alpha = .82f), style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                QualityBadge(summary.badge, summary.badgeTone)
            }
            Spacer(Modifier.height(5.dp))
            Row(verticalAlignment = Alignment.Bottom) {
                Text(summary.total.value, color = foreground, style = MaterialTheme.typography.headlineLarge.copy(fontSize = if (detail) 38.sp else 42.sp, lineHeight = if (detail) 42.sp else 46.sp, fontWeight = FontWeight.ExtraBold, fontFeatureSettings = "tnum"))
                if (summary.total.unit.isNotEmpty()) {
                    Text(summary.total.unit, color = foreground.copy(alpha = .72f), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, modifier = Modifier.padding(start = 7.dp, bottom = 6.dp))
                }
            }
            Row(Modifier.fillMaxWidth().padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SplitAmount("蜂窝", summary.cellular, Color.Unspecified, Modifier.weight(1f), foreground)
                SplitAmount("Wi‑Fi", summary.wifi, Color.Unspecified, Modifier.weight(1f), foreground)
            }
            summary.provisionalLine?.let { line ->
                Spacer(Modifier.height(9.dp))
                Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.Top) {
                    ProvisionalMark()
                    Spacer(Modifier.width(7.dp))
                    Text(line, color = foreground.copy(alpha = .82f), style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                }
            }
            summary.coverageLine?.let { line ->
                Spacer(Modifier.height(7.dp))
                Text(line, color = if (mutedSurface) MaterialTheme.colorScheme.onSurfaceVariant else foreground.copy(alpha = .82f), style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

private fun summaryAccessible(summary: UsageSummaryUi): String = buildString {
    append("${summary.title}，${summary.badge}，合计 ${summary.total.spokenText}，蜂窝 ${summary.cellular.spokenText}，Wi‑Fi ${summary.wifi.spokenText}")
    summary.provisionalLine?.let { append("，$it") }
    summary.coverageLine?.let { append("，$it") }
}

@Composable
private fun SplitAmount(label: String, amount: dev.trafficlight.app.domain.FormattedAmount, unused: Color, modifier: Modifier, foreground: Color) {
    val colors = LocalTrafficDataColors.current
    val dot = if (label == "蜂窝") colors.cellular else colors.wifi
    Column(modifier.clip(InnerShape).background(MaterialTheme.colorScheme.surface.copy(alpha = .58f)).padding(horizontal = 10.dp, vertical = 9.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(7.dp).clip(CircleShape).background(dot))
            Spacer(Modifier.width(5.dp))
            Text(label, color = foreground.copy(alpha = .75f), style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold)
        }
        Text(amount.fullText, color = foreground, style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold, fontFeatureSettings = "tnum"))
    }
}

@Composable
private fun ProvisionalMark() {
    val color = LocalContentColorCompat()
    Canvas(Modifier.padding(top = 4.dp).size(width = 16.dp, height = 9.dp)) {
        val step = 4.dp.toPx()
        var x = -size.height
        while (x < size.width) {
            drawLine(color, Offset(x, size.height), Offset(x + size.height, 0f), strokeWidth = 2.dp.toPx())
            x += step
        }
    }
}

@Composable
private fun LocalContentColorCompat(): Color = MaterialTheme.colorScheme.onSurfaceVariant

@Composable
fun NoticeCard(notice: NoticeUi, onAction: (() -> Unit)? = null, modifier: Modifier = Modifier) {
    val colors = LocalTrafficDataColors.current
    val background = when (notice.tone) {
        NoticeTone.WARNING, NoticeTone.INFO -> colors.warningContainer
        NoticeTone.ERROR -> MaterialTheme.colorScheme.errorContainer
    }
    val foreground = when (notice.tone) {
        NoticeTone.WARNING, NoticeTone.INFO -> colors.onWarningContainer
        NoticeTone.ERROR -> MaterialTheme.colorScheme.onErrorContainer
    }
    Surface(modifier = modifier.fillMaxWidth().semantics(mergeDescendants = true) {}, shape = RoundedCornerShape(16.dp), color = background) {
        Row(Modifier.padding(horizontal = 12.dp, vertical = 10.dp), verticalAlignment = Alignment.Top) {
            Box(Modifier.padding(top = 1.dp).size(24.dp).clip(CircleShape).background(foreground.copy(alpha = .12f)), contentAlignment = Alignment.Center) {
                Text(if (notice.tone == NoticeTone.ERROR) "!" else "i", color = foreground, fontWeight = FontWeight.ExtraBold)
            }
            Spacer(Modifier.width(9.dp))
            Column(Modifier.weight(1f)) {
                Text(notice.title, color = foreground, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.ExtraBold)
                Text(notice.message, color = foreground.copy(alpha = .9f), style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 2.dp))
                if (notice.actionLabel != null && onAction != null) {
                    TextButton(onClick = onAction, modifier = Modifier.heightIn(min = 48.dp)) {
                        Text(notice.actionLabel, color = foreground, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}

@Composable
fun RefreshProgress(modifier: Modifier = Modifier) {
    Column(modifier.fillMaxWidth().semantics { contentDescription = "正在更新，已保留上次显示的数据" }) {
        LinearProgressIndicator(Modifier.fillMaxWidth().height(3.dp))
        Text("正在更新 · 已保留上次显示的数据", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(top = 4.dp))
    }
}

@Composable
fun TrendChartCard(trend: TrendUi, modifier: Modifier = Modifier) {
    val colors = LocalTrafficDataColors.current
    Surface(modifier = modifier.fillMaxWidth(), shape = CardShape, color = MaterialTheme.colorScheme.surface, border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text(trend.title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.ExtraBold)
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    LegendDot("蜂窝", colors.cellular)
                    LegendDot("Wi‑Fi", colors.wifi)
                }
            }
            if (trend.points.isEmpty()) {
                Text(trend.emptyMessage ?: "暂无可绘制趋势", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(vertical = 24.dp))
            } else {
                val maxTotal = trend.points.mapNotNull { it.knownTotal }.maxOrNull() ?: BigInteger.ZERO
                val peak = trend.points.mapNotNull { it.knownTotal }.maxOrNull()?.let { dev.trafficlight.app.domain.ByteFormatter.format(it) }
                TrendBars(points = trend.points, maxTotal = maxTotal, trend = trend)
                TrendAxis(trend.points)
                if (peak != null) {
                    Text("最高 ${peak.fullText} · ${trend.points.size} 个有观测的时间点", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(top = 6.dp))
                }
            }
        }
    }
}

@Composable
private fun LegendDot(label: String, color: Color) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(7.dp).clip(CircleShape).background(color))
        Spacer(Modifier.width(4.dp))
        Text(label, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelSmall)
    }
}

@Composable
private fun TrendBars(points: List<TrendPointUi>, maxTotal: BigInteger, trend: TrendUi) {
    val colors = LocalTrafficDataColors.current
    val maxValue = maxTotal.toDouble().coerceAtLeast(1.0)
    val grid = MaterialTheme.colorScheme.outlineVariant
    Canvas(
        modifier = Modifier.fillMaxWidth().height(132.dp).padding(top = 10.dp).semantics {
            contentDescription = trend.accessibleSummary
        },
    ) {
        repeat(4) { index ->
            val y = size.height * index / 3f
            drawLine(grid.copy(alpha = .55f), Offset(0f, y), Offset(size.width, y), strokeWidth = 1.dp.toPx())
        }
        val slot = size.width / points.size.coerceAtLeast(1)
        val barWidth = (slot * .58f).coerceAtMost(20.dp.toPx()).coerceAtLeast(2.dp.toPx())
        points.forEachIndexed { index, point ->
            val cell = point.cellularBytes?.toDouble() ?: 0.0
            val wifi = point.wifiBytes?.toDouble() ?: 0.0
            if (point.cellularBytes == null && point.wifiBytes == null) return@forEachIndexed
            val total = cell + wifi
            if (total <= 0.0) return@forEachIndexed
            val height = (size.height * (total / maxValue)).toFloat().coerceAtLeast(2.dp.toPx())
            val left = slot * index + (slot - barWidth) / 2f
            val top = size.height - height
            val radius = minOf(4.dp.toPx(), barWidth / 2f)
            val path = Path().apply { addRoundRect(androidx.compose.ui.geometry.RoundRect(left, top, left + barWidth, size.height, CornerRadius(radius, radius))) }
            val alpha = if (point.provisional || point.firstPartial) .62f else .96f
            clipPath(path) {
                val cellHeight = (height * (cell / total)).toFloat()
                val wifiHeight = height - cellHeight
                drawRect(colors.wifi.copy(alpha = alpha), Offset(left, top), Size(barWidth, wifiHeight))
                drawRect(colors.cellular.copy(alpha = alpha), Offset(left, top + wifiHeight), Size(barWidth, cellHeight))
            }
        }
    }
}

@Composable
private fun TrendAxis(points: List<TrendPointUi>) {
    val indices = rememberAxisIndices(points.size)
    Row(Modifier.fillMaxWidth().padding(top = 5.dp), horizontalArrangement = Arrangement.SpaceBetween) {
        indices.forEach { index ->
            val point = points[index]
            Text(
                text = point.label,
                color = if (point.provisional) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.labelSmall.copy(
                    fontWeight = if (point.provisional) FontWeight.ExtraBold else FontWeight.Normal,
                    fontFeatureSettings = "tnum",
                ),
            )
        }
    }
}

private fun rememberAxisIndices(size: Int): List<Int> {
    if (size <= 0) return emptyList()
    if (size <= 5) return (0 until size).toList()
    return listOf(0, size / 4, size / 2, size * 3 / 4, size - 1).distinct()
}

@Composable
fun RankingHeading(ranking: RankingUi, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxWidth().padding(top = 6.dp, bottom = 2.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
            Column(Modifier.weight(1f)) {
                Text(ranking.title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.ExtraBold)
                Text("按本周期观测用量 · ${ranking.rows.size} 项", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
            }
            QualityBadge(ranking.statusLabel, ranking.statusTone)
        }
    }
}

@Composable
fun RankingRow(
    row: RankingRowUi,
    icons: AppIconResolver,
    onOpen: (String) -> Unit,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
) {
    val shape = if (row.reconciliationNote != null) RoundedCornerShape(15.dp) else RoundedCornerShape(12.dp)
    val background = if (row.reconciliationNote != null) MaterialTheme.colorScheme.surfaceVariant.copy(alpha = .55f) else Color.Transparent
    val clickable = Modifier.then(
        if (row.canOpenDetail && row.subjectId != null) Modifier.clickable { onOpen(row.subjectId) } else Modifier,
    )
    Row(
        modifier = modifier.fillMaxWidth().heightIn(min = if (compact) 62.dp else 68.dp).clip(shape).background(background).then(clickable)
            .padding(horizontal = 4.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AppIconBadge(
            label = row.label,
            initial = row.initial,
            packageName = if (row.kind == SubjectKind.APPLICATION) row.currentPackageName else null,
            resolver = icons,
            specialGlyph = specialGlyph(row.kind),
            size = if (compact) 32.dp else 36.dp,
        )
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(row.label, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                Spacer(Modifier.width(8.dp))
                Text(row.total.fullText, style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.ExtraBold, fontFeatureSettings = "tnum"), maxLines = 1)
            }
            Row(Modifier.fillMaxWidth().padding(top = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "蜂窝 ${row.cellular.fullText} · Wi‑Fi ${row.wifi.fullText}${if (row.provisional) " · 含临时" else ""}",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                    maxLines = 2,
                    modifier = Modifier.weight(1f),
                )
                row.shareText?.let { share ->
                    Spacer(Modifier.width(6.dp))
                    Text(share, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"))
                }
            }
            Spacer(Modifier.height(5.dp))
            CompositionBar(row.cellularFraction, row.wifiFraction, row.kind, "${row.label} 蜂窝和 Wi‑Fi 构成")
            row.reconciliationNote?.let { note ->
                Text(note, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 5.dp))
            }
        }
    }
}

private fun specialGlyph(kind: SubjectKind): String = when (kind) {
    SubjectKind.HOTSPOT -> "热"
    SubjectKind.OTHER_USER -> "用"
    SubjectKind.UNATTRIBUTED -> "差"
    SubjectKind.SYSTEM_OR_SPECIAL -> "系"
    SubjectKind.SHARED_OR_UNRESOLVED -> "合"
    SubjectKind.APPLICATION -> "应"
}

@Composable
private fun CompositionBar(cellular: Float?, wifi: Float?, kind: SubjectKind, description: String) {
    val colors = LocalTrafficDataColors.current
    Canvas(Modifier.fillMaxWidth().height(6.dp).semantics { contentDescription = description }) {
        val radius = CornerRadius(size.height / 2f, size.height / 2f)
        drawRoundRect(colors.track, cornerRadius = radius)
        val path = Path().apply { addRoundRect(androidx.compose.ui.geometry.RoundRect(0f, 0f, size.width, size.height, radius)) }
        clipPath(path) {
            if (kind != SubjectKind.APPLICATION && (cellular != null || wifi != null)) {
                drawRect(colors.other, size = size)
            } else {
                val c = (cellular ?: 0f).coerceIn(0f, 1f) * size.width
                val w = (wifi ?: 0f).coerceIn(0f, 1f) * size.width
                if (c > 0f) drawRect(colors.cellular, size = Size(c, size.height))
                if (w > 0f) drawRect(colors.wifi, Offset(c, 0f), Size(w.coerceAtMost(size.width - c), size.height))
            }
        }
    }
}

@Composable
fun RankingNotice(ranking: RankingUi, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxWidth().padding(top = 8.dp)) {
        ranking.notice?.let { NoticeCard(it, modifier = Modifier.padding(bottom = 8.dp)) }
        Text(ranking.footNote, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(vertical = 8.dp))
    }
}

@Composable
fun CompositionCard(summary: dev.trafficlight.app.domain.NetworkCompositionUi, modifier: Modifier = Modifier) {
    Surface(modifier = modifier.fillMaxWidth(), shape = CardShape, color = MaterialTheme.colorScheme.surface, border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("网络构成", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.ExtraBold)
                Text(summary.summary, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"))
            }
            Spacer(Modifier.height(8.dp))
            CompositionBar(summary.cellularFraction, summary.wifiFraction, SubjectKind.APPLICATION, summary.accessibleSummary)
            Row(Modifier.fillMaxWidth().padding(top = 7.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("蜂窝 ${summary.cellular.fullText}", style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"))
                Text("Wi‑Fi ${summary.wifi.fullText}", style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"))
            }
        }
    }
}

@Composable
fun StartupScreen(title: String, preparing: Boolean, failure: String? = null, onRetry: () -> Unit = {}) {
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        if (preparing) CircularProgressIndicator() else Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) { Text("!", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.ExtraBold) }
        Spacer(Modifier.height(18.dp))
        Text(if (preparing) "正在准备本机账本" else title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.ExtraBold)
        Text(failure ?: "从这一刻开始记录；授权前不会创建空账本。", color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 8.dp, start = 24.dp, end = 24.dp))
        if (!preparing && failure != null) TextButton(onClick = onRetry, modifier = Modifier.heightIn(min = 48.dp)) { Text("重试") }
    }
}
