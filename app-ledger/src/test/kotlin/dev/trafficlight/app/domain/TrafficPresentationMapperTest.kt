package dev.trafficlight.app.domain

import dev.trafficlight.ledger.model.AppDetail
import dev.trafficlight.ledger.model.BigBytes
import dev.trafficlight.ledger.model.CoverageGap
import dev.trafficlight.ledger.model.CoverageStatus
import dev.trafficlight.ledger.model.CoverageSummary
import dev.trafficlight.ledger.model.CoverageWindowSource
import dev.trafficlight.ledger.model.Consistency
import dev.trafficlight.ledger.model.DataQuality
import dev.trafficlight.ledger.model.GapId
import dev.trafficlight.ledger.model.LedgerId
import dev.trafficlight.ledger.model.LedgerMeta
import dev.trafficlight.ledger.model.ObservedCoverage
import dev.trafficlight.ledger.model.PeriodWindow
import dev.trafficlight.ledger.model.PresentationSelection
import dev.trafficlight.ledger.model.RangeKind
import dev.trafficlight.ledger.model.RankRow
import dev.trafficlight.ledger.model.RankSubject
import dev.trafficlight.ledger.model.RankingResult
import dev.trafficlight.ledger.model.SourceStatus
import dev.trafficlight.ledger.model.SubjectId
import dev.trafficlight.ledger.model.SubjectKind
import dev.trafficlight.ledger.model.TrafficOverview
import dev.trafficlight.ledger.model.Transport
import dev.trafficlight.ledger.model.TrendGrain
import dev.trafficlight.ledger.model.TrendPoint
import dev.trafficlight.ledger.model.TrendSeries
import dev.trafficlight.ledger.model.UsageSlice
import dev.trafficlight.ledger.model.WeekStart
import java.math.BigDecimal
import java.math.BigInteger
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TrafficPresentationMapperTest {
    private val ledgerId = LedgerId("ledger-ui-test")
    private val zone: ZoneId = ZoneOffset.UTC
    private val start = Instant.parse("2026-12-01T00:00:00Z")
    private val naturalEnd = Instant.parse("2027-01-01T00:00:00Z")
    private val asOf = Instant.parse("2026-12-31T10:32:00Z")
    private val meta = LedgerMeta(
        ledgerId = ledgerId,
        enabledAtUtc = Instant.parse("2026-12-31T14:20:00Z"),
        zoneId = zone,
        rulesVersion = 1,
        schemaVersion = 2,
        weekStart = WeekStart.MONDAY,
    )
    private val window = PeriodWindow(
        ledgerId = ledgerId,
        kind = RangeKind.MONTH,
        anchorLocalDate = LocalDate.of(2026, 12, 1),
        zoneId = zone,
        weekStart = WeekStart.MONDAY,
        startUtc = start,
        endUtcExclusive = naturalEnd,
        queryEndUtcExclusive = asOf,
        asOfUtc = asOf,
        label = "2026-12",
    )

    private fun bytes(value: Long): BigBytes = BigBytes(BigInteger.valueOf(value), BigInteger.ZERO)

    private fun quality(
        source: SourceStatus = SourceStatus.OK,
        coverage: CoverageStatus = CoverageStatus.REPORTED,
        consistency: Consistency = Consistency.MATCHED,
        gaps: Int = 0,
        provisional: Boolean = false,
        summary: CoverageSummary = CoverageSummary.NONE,
    ) = DataQuality(source, coverage, consistency, gaps, provisional, summary)

    private fun slice(
        transport: Transport?,
        accepted: BigBytes? = null,
        provisional: BigBytes? = null,
        dataQuality: DataQuality = quality(provisional = provisional != null),
    ) = UsageSlice(transport, accepted, provisional, dataQuality)

    private fun overview(
        cell: UsageSlice = slice(Transport.CELLULAR),
        wifi: UsageSlice = slice(Transport.WIFI),
        gaps: List<CoverageGap> = emptyList(),
    ) = TrafficOverview(window, cell, wifi, gaps)

    private fun ranking(
        rows: List<RankRow> = emptyList(),
        complete: Boolean = true,
        quality: DataQuality = quality(),
    ): RankingResult {
        val acceptedCell = rows.mapNotNull { it.acceptedCellular }.foldOrNull(BigBytes::plus)
        val acceptedWifi = rows.mapNotNull { it.acceptedWifi }.foldOrNull(BigBytes::plus)
        return RankingResult(
            period = window,
            rows = rows,
            acceptedDeviceCellular = acceptedCell,
            acceptedDeviceWifi = acceptedWifi,
            acceptedDeviceTotal = if (acceptedCell != null && acceptedWifi != null) acceptedCell + acceptedWifi else null,
            rankingComplete = complete,
            quality = quality,
            gaps = emptyList(),
        )
    }

    private fun <T> List<T>.foldOrNull(operation: (T, T) -> T): T? = when {
        isEmpty() -> null
        size == 1 -> first()
        else -> drop(1).fold(first(), operation)
    }

    private fun emptyTrend(dataQuality: DataQuality = quality()) = TrendSeries(window, TrendGrain.DAY, emptyList(), false, dataQuality)

    private fun map(
        overview: TrafficOverview,
        ranking: RankingResult = ranking(),
        trend: TrendSeries = emptyTrend(),
        detail: AppDetail? = null,
        presentations: Map<SubjectId, SubjectPresentation> = emptyMap(),
        paused: Boolean = false,
        meta: LedgerMeta = this.meta,
    ) = TrafficPresentationMapper.map(meta, overview, trend, ranking, detail, presentations, paused)

    @Test fun formatterUsesBinaryUnitsAndNeverFormatsNullAsZero() {
        assertEquals("0 B", ByteFormatter.format(BigInteger.ZERO).fullText)
        assertEquals("1023 B", ByteFormatter.format(BigInteger.valueOf(1023)).fullText)
        assertEquals("1.0 KB", ByteFormatter.format(BigInteger.valueOf(1024)).fullText)
        assertEquals("1.5 MB", ByteFormatter.format(BigInteger.valueOf(1024L * 1024L * 3L / 2L)).fullText)
        assertEquals("—", ByteFormatter.format(null).value)
        assertEquals("未知", ByteFormatter.format(null).fullText)
        assertTrue(ByteFormatter.format(BigInteger.ZERO).spokenText.contains("字节"))
    }

    @Test fun acceptedAndProvisionalStayDistinctWhileTotalAddsBoth() {
        val model = map(
            overview(
                slice(Transport.CELLULAR, accepted = bytes(2048), provisional = bytes(1024), dataQuality = quality(provisional = true)),
                slice(Transport.WIFI, accepted = bytes(3072), dataQuality = quality()),
            ),
        )
        assertEquals("6.0 KB", model.summary.total.fullText)
        assertEquals("完整设备口径", model.summary.badge)
        assertEquals("含今日临时 1.0 KB · 截至 10:32", model.summary.provisionalLine)
        assertTrue(model.summary.hasProvisional)
        assertFalse(model.summary.knownZero)
        assertNull(model.summaryNotice)
        assertEquals("3.0 KB", model.summary.cellular.fullText)
        assertEquals("3.0 KB", model.summary.wifi.fullText)
    }

    @Test fun provisionalOnlyCannotLookLikeAcceptedData() {
        val only = slice(Transport.WIFI, provisional = bytes(4096), dataQuality = quality(provisional = true))
        val model = map(
            overview(wifi = only),
            ranking = ranking(complete = false, quality = quality(provisional = true)),
        )
        assertEquals("4.0 KB", model.summary.total.fullText)
        assertEquals("今日临时", model.summary.badge)
        assertEquals("今日临时 4.0 KB · 截至 10:32", model.summary.provisionalLine)
        assertTrue(model.summaryNotice?.title.orEmpty().contains("尚在记录"))
        assertEquals("排行仅含今日临时值", model.ranking.notice?.title)
    }

    @Test fun explicitZeroIsKnownZeroWhileMissingEvidenceIsUnknown() {
        val knownZero = map(
            overview(
                slice(Transport.CELLULAR, accepted = BigBytes.ZERO),
                slice(Transport.WIFI, accepted = BigBytes.ZERO),
            ),
        )
        assertEquals("0 B", knownZero.summary.total.fullText)
        assertTrue(knownZero.summary.knownZero)
        assertEquals("完整设备口径", knownZero.summary.badge)

        val unknown = map(
            overview(
                slice(Transport.CELLULAR, dataQuality = quality(SourceStatus.UNKNOWN, CoverageStatus.UNKNOWN, Consistency.NOT_ASSESSABLE)),
                slice(Transport.WIFI, dataQuality = quality(SourceStatus.UNKNOWN, CoverageStatus.UNKNOWN, Consistency.NOT_ASSESSABLE)),
            ),
            ranking = ranking(complete = false, quality = quality(SourceStatus.UNKNOWN, CoverageStatus.UNKNOWN, Consistency.NOT_ASSESSABLE)),
            trend = emptyTrend(quality(SourceStatus.UNKNOWN, CoverageStatus.UNKNOWN, Consistency.NOT_ASSESSABLE)),
        )
        assertEquals("—", unknown.summary.total.value)
        assertEquals("未知", unknown.summary.total.fullText)
        assertFalse(unknown.summary.knownZero)
        assertEquals("暂无记录", unknown.summary.badge)
        assertEquals("本月设备用量", unknown.summary.title)
    }

    @Test fun firstDayPartialShowsObservedAmountAndActualStartWithoutZeroBars() {
        val coverage = ObservedCoverage(
            nominalStartUtc = Instant.parse("2026-12-31T00:00:00Z"),
            nominalEndUtcExclusive = naturalEnd,
            coverageStartUtc = meta.enabledAtUtc,
            coverageEndUtcExclusive = naturalEnd,
            source = CoverageWindowSource.TRACKING_START,
        )
        val q = quality(provisional = true, summary = CoverageSummary(listOf(coverage)))
        val cell = slice(Transport.CELLULAR, accepted = bytes(8192), dataQuality = q)
        val provisionalSlice = slice(Transport.WIFI, provisional = bytes(2048), dataQuality = q)
        val points = TrendGrain.DAY.let {
            listOf(
                TrendPoint(
                    startUtc = coverage.nominalStartUtc,
                    endUtcExclusive = naturalEnd,
                    cellular = cell,
                    wifi = provisionalSlice,
                ),
            )
        }
        val trend = TrendSeries(window, TrendGrain.DAY, points, false, q)
        val model = map(overview(cell, provisionalSlice), ranking = ranking(complete = false, quality = q), trend = trend)
        assertEquals("10.0 KB", model.summary.total.fullText)
        assertEquals("部分覆盖", model.summary.badge)
        assertEquals("从 12月31日 14:20 开始记录；此前未知", model.summary.coverageLine)
        assertEquals("本月已记录用量", model.summary.title)
        assertEquals(1, model.trend.points.size)
        assertEquals(BigInteger.valueOf(8192), model.trend.points.single().cellularBytes)
        assertTrue(model.trend.points.single().firstPartial)
        assertTrue(model.trend.points.single().provisional)
        assertTrue(model.trend.accessibleSummary.contains("部分覆盖"))
    }

    @Test fun conflictAndGapsRetainDeviceTotalButHideEveryRankingShare() {
        val id = SubjectId("app-video")
        val q = quality(consistency = Consistency.UID_GREATER_CONFLICT, gaps = 2, provisional = true)
        val row = RankRow(
            subject = RankSubject(SubjectKind.APPLICATION, id),
            acceptedCellular = bytes(2048),
            acceptedWifi = null,
            provisionalCellular = null,
            provisionalWifi = bytes(1024),
            shareOfAcceptedDevice = BigDecimal("0.56"), // deliberately present: mapper must suppress it
        )
        val special = RankRow(RankSubject(SubjectKind.UNATTRIBUTED), null, null, null, null, BigDecimal("0.1"))
        val model = map(
            overview(
                slice(Transport.CELLULAR, accepted = bytes(4096), dataQuality = q),
                slice(Transport.WIFI, accepted = bytes(4096), dataQuality = q),
            ),
            ranking = ranking(listOf(row, special), complete = false, quality = q),
        )
        assertEquals("8.0 KB", model.summary.total.fullText)
        assertEquals("部分覆盖", model.summary.badge)
        assertTrue(model.summaryNotice?.title.orEmpty().contains("数据不完整"))
        assertEquals("已知部分", model.ranking.statusLabel)
        assertTrue(model.ranking.rows.none { it.shareText != null })
        assertEquals("排行不完整", model.ranking.notice?.title)
        assertTrue(model.ranking.notice?.message.orEmpty().contains("不会猜给某个应用"))
        assertEquals("未归因 / 系统差额", model.ranking.rows[1].label)
        assertNotNull(model.ranking.rows[1].reconciliationNote)
        assertFalse(model.ranking.rows[1].canOpenDetail)
    }

    @Test fun completeConfirmedRankingCanShowShareButProvisionalRowsDoNot() {
        val first = SubjectId("app-one")
        val second = SubjectId("app-two")
        val rows = listOf(
            RankRow(RankSubject(SubjectKind.APPLICATION, first), bytes(4096), bytes(0), null, null, BigDecimal("0.50")),
            RankRow(RankSubject(SubjectKind.APPLICATION, second), bytes(2048), bytes(2048), bytes(1024), null, BigDecimal("0.50")),
        )
        val model = map(
            overview(slice(Transport.CELLULAR, accepted = bytes(8192)), slice(Transport.WIFI, accepted = bytes(0))),
            ranking = ranking(rows, complete = true),
            presentations = mapOf(first to SubjectPresentation("视频", "com.example.video")),
        )
        assertEquals("完整设备口径", model.ranking.statusLabel)
        assertEquals("50%", model.ranking.rows[0].shareText)
        assertNull("a row containing today's temporary bytes has no accepted-device share", model.ranking.rows[1].shareText)
        assertTrue(model.ranking.rows[0].canOpenDetail)
        assertEquals("com.example.video", model.ranking.rows[0].currentPackageName)
        assertEquals("含今日临时", model.ranking.notice?.title)
    }

    @Test fun deniedKeepsLastAcceptedValueAndRestorationReturnsToNormal() {
        val cell = slice(Transport.WIFI, accepted = bytes(2048), dataQuality = quality(provisional = true))
        val paused = map(
            overview(wifi = cell),
            ranking = ranking(quality = quality()),
            paused = true,
        )
        assertEquals("2.0 KB", paused.summary.total.fullText)
        assertEquals("上次记录", paused.summary.badge)
        assertTrue(paused.accessPaused)
        assertEquals("更新已暂停", paused.summaryNotice?.title)
        assertEquals("重新授权", paused.summaryNotice?.actionLabel)
        assertFalse(paused.summary.knownZero)

        val restored = map(overview(wifi = cell), ranking = ranking(quality = quality()), paused = false)
        assertEquals("2.0 KB", restored.summary.total.fullText)
        assertEquals("完整设备口径", restored.summary.badge)
        assertNull(restored.summaryNotice)
    }

    @Test fun deniedSourceAlsoPausesWithoutErasingAcceptedValues() {
        val q = quality(source = SourceStatus.DENIED, provisional = false)
        val model = map(
            overview(slice(Transport.CELLULAR, accepted = bytes(4096), dataQuality = q)),
            ranking = ranking(quality = q),
        )
        assertEquals("4.0 KB", model.summary.total.fullText)
        assertEquals("上次记录", model.summary.badge)
        assertEquals("更新已暂停", model.summaryNotice?.title)
    }

    @Test fun refreshErrorRetainsOldValueAndIsRetryable() {
        val model = map(
            overview(slice(Transport.CELLULAR, accepted = bytes(8192), dataQuality = quality(source = SourceStatus.ERROR))),
            ranking = ranking(quality = quality(source = SourceStatus.ERROR)),
        )
        assertEquals("8.0 KB", model.summary.total.fullText)
        assertEquals("已保留用量", model.summary.badge)
        assertEquals("暂时无法更新", model.summaryNotice?.title)
        assertEquals("重试", model.summaryNotice?.actionLabel)
    }

    @Test fun partialSourceIsLabelledIncompleteWithoutChangingAmount() {
        val q = quality(source = SourceStatus.PARTIAL, gaps = 1)
        val model = map(
            overview(slice(Transport.WIFI, accepted = bytes(12288), dataQuality = q)),
            ranking = ranking(complete = false, quality = q),
        )
        assertEquals("12.0 KB", model.summary.total.fullText)
        assertEquals("部分覆盖", model.summary.badge)
        assertEquals("本月数据不完整", model.summaryNotice?.title)
    }

    @Test fun detailReusesPeriodCompositionAndProvisionalSemantics() {
        val id = SubjectId("app-one")
        val cell = slice(Transport.CELLULAR, accepted = bytes(3072), provisional = bytes(1024), dataQuality = quality(provisional = true))
        val wifi = slice(Transport.WIFI, accepted = bytes(4096), dataQuality = quality())
        val trend = TrendSeries(window, TrendGrain.DAY, emptyList(), false, quality())
        val presentation = PresentationSelection.at(id, emptyList(), asOf)
        val detail = AppDetail(
            subjectId = id,
            presentation = presentation,
            period = window,
            total = slice(null, accepted = bytes(7168), provisional = bytes(1024), dataQuality = quality(provisional = true)),
            composition = listOf(cell, wifi),
            trend = trend,
            quality = quality(provisional = true),
        )
        val model = map(
            overview(slice(Transport.CELLULAR, bytes(5120), bytes(1024)), slice(Transport.WIFI, bytes(8192))),
            detail = detail,
            presentations = mapOf(id to SubjectPresentation("视频", "com.example.video")),
        )
        val ui = model.detail
        assertNotNull(ui)
        assertEquals(id.value, ui!!.subjectId)
        assertEquals("视频", ui.label)
        assertEquals(model.period.headline, ui.periodLabel)
        assertEquals("8.0 KB", ui.summary.total.fullText)
        assertEquals("含今日临时 1.0 KB · 截至 10:32", ui.summary.provisionalLine)
        assertEquals("蜂窝 50% · Wi‑Fi 50%", ui.composition.summary)
    }
}
