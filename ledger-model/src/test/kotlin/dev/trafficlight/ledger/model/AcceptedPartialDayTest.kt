package dev.trafficlight.ledger.model

import java.math.BigInteger
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AcceptedPartialDayTest {
    private val date = LocalDate.of(2026, 1, 5)
    private val start = Instant.parse("2026-01-05T12:00:00Z")
    private val meta = LedgerMeta(
        ledgerId = UTC_LEDGER,
        enabledAtUtc = start,
        zoneId = ZoneOffset.UTC,
        rulesVersion = 2,
        schemaVersion = 2,
    )
    private val afterHistory = Instant.parse("2026-01-08T12:00:00Z")
    private val app = SubjectId("partial-app")

    @Test
    fun `accepted partial day is one history point in every range and hours never double count`() = runTest {
        val store = InMemoryLedgerReadStore(meta)
        val component = RawComponent(10_001, RawBytes(60, 0))
        val partialBase = submissionWithAttributions(
            date,
            RawBytes(100, 0),
            listOf(component),
            listOf(AttributionResolution.app(10_001, app)),
            transport = Transport.CELLULAR,
            observedAt = Instant.parse("2026-01-06T00:05:00Z"),
        )
        val partial = partialBase.copy(observedWindow = ObservedWindow.tracking(partialBase.key, start)).accepted("partial-day")
        val wifiBase = submission(date, RawBytes.ZERO, emptyList(), transport = Transport.WIFI, observedAt = Instant.parse("2026-01-06T00:05:01Z"))
        val wifi = wifiBase.copy(observedWindow = ObservedWindow.tracking(wifiBase.key, start)).accepted("partial-wifi-zero")
        val full = submission(LocalDate.of(2026, 1, 6), RawBytes(50, 0), emptyList()).accepted("full-next")
        val hourBounds = Instant.parse("2026-01-05T13:00:00Z") to Instant.parse("2026-01-05T14:00:00Z")
        val hourKey = CellKey(UTC_LEDGER, Grain.HOUR, hourBounds.first, hourBounds.second, Transport.CELLULAR)
        val hourBase = submission(date, RawBytes(20, 0), emptyList(), grain = Grain.HOUR)
        val hour = hourBase.copy(key = hourKey, observedWindow = ObservedWindow.natural(hourKey)).accepted("hour")
        store.putAccepted(partial)
        store.putAccepted(wifi)
        store.putAccepted(full)
        store.putAccepted(hour)

        val engine = LedgerQueryEngine(store) { afterHistory }
        suspend fun overview(kind: RangeKind) = engine.overview(PeriodRequest(kind, date, UTC_LEDGER))

        val day = overview(RangeKind.DAY)
        val week = overview(RangeKind.WEEK)
        val month = overview(RangeKind.MONTH)
        val year = overview(RangeKind.YEAR)
        val all = overview(RangeKind.ALL)
        assertEquals(BigInteger.valueOf(100), day.cellular.acceptedBytes!!.totalBytes)
        listOf(week, month, year, all).forEach { assertEquals(BigInteger.valueOf(150), it.cellular.acceptedBytes!!.totalBytes) }
        assertEquals(start, all.period.startUtc)
        assertTrue(day.cellular.quality.coverage.isPartial)
        val coverage = day.cellular.quality.coverage.partialWindows.single()
        assertEquals(start, coverage.coverageStartUtc)
        assertEquals(Instant.parse("2026-01-06T00:00:00Z"), coverage.coverageEndUtcExclusive)
        assertEquals(CoverageWindowSource.TRACKING_START, coverage.source)

        val weekTrend = engine.trend(week.period)
        assertEquals(TrendGrain.DAY, weekTrend.grain)
        assertEquals(
            listOf(Instant.parse("2026-01-05T00:00:00Z"), Instant.parse("2026-01-06T00:00:00Z")),
            weekTrend.points.map { it.startUtc },
        )
        assertEquals(2, weekTrend.points.size)
        assertTrue(weekTrend.points[0].cellular.quality.coverage.isPartial)
        assertFalse(weekTrend.points[1].cellular.quality.coverage.isPartial)
        assertTrue(weekTrend.quality.coverage.isPartial)
        assertEquals(1, engine.trend(year.period).points.size)
        assertEquals(BigInteger.valueOf(150), engine.trend(year.period).points.single().cellular.acceptedBytes!!.totalBytes)
        assertEquals(1, engine.trend(all.period).points.size)

        val ranking = engine.ranking(PeriodRequest(RangeKind.DAY, date, UTC_LEDGER))
        assertFalse(ranking.rankingComplete)
        assertEquals(BigInteger.valueOf(100), ranking.acceptedDeviceTotal!!.totalBytes)
        assertTrue(ranking.rows.all { it.shareOfAcceptedDevice == null })
        val row = ranking.rows.single { it.subject == RankSubject(SubjectKind.APPLICATION, app) }
        assertEquals(BigInteger.valueOf(60), row.acceptedCellular!!.totalBytes)
        assertTrue(ranking.quality.coverage.isPartial)

        val detail = engine.appDetail(PeriodRequest(RangeKind.DAY, date, UTC_LEDGER), app)
        assertEquals(BigInteger.valueOf(60), detail.total.acceptedBytes!!.totalBytes)
        assertTrue(detail.quality.coverage.isPartial)
        assertEquals(start, detail.quality.coverage.partialWindows.single().coverageStartUtc)
        assertTrue(detail.trend.quality.coverage.isPartial)
    }

    @Test
    fun `provisional open day becomes accepted closed partial day without retaining both`() = runTest {
        val store = InMemoryLedgerReadStore(meta)
        val clock = Instant.parse("2026-01-05T20:00:00Z")
        val provisionalBase = submission(date, RawBytes(100, 0), emptyList(), recordClass = RecordClass.PROVISIONAL)
        val provisional = provisionalBase.copy(
            observedWindow = ObservedWindow.open(provisionalBase.key, start, clock),
        ).provisional("open")
        store.putProvisional(provisional)
        val engine = LedgerQueryEngine(store) { clock }
        val request = PeriodRequest(RangeKind.DAY, date, UTC_LEDGER)
        val before = engine.overview(request)
        assertNull(before.cellular.acceptedBytes)
        assertEquals(BigInteger.valueOf(100), before.cellular.provisionalBytes!!.totalBytes)
        assertTrue(before.cellular.quality.hasProvisionalValue)
        assertTrue(before.cellular.quality.coverage.isPartial)
        assertEquals(clock, before.cellular.quality.coverage.windows.single().coverageEndUtcExclusive)

        val acceptedBase = submission(date, RawBytes(120, 0), emptyList(), observedAt = Instant.parse("2026-01-06T00:01:00Z"))
        store.putAccepted(acceptedBase.copy(observedWindow = ObservedWindow.tracking(acceptedBase.key, start)).accepted("closed"))
        store.removeProvisional(provisional)
        val afterEngine = LedgerQueryEngine(store) { Instant.parse("2026-01-06T00:02:00Z") }
        val after = afterEngine.overview(request)
        assertEquals(BigInteger.valueOf(120), after.cellular.acceptedBytes!!.totalBytes)
        assertNull(after.cellular.provisionalBytes)
        assertFalse(after.cellular.quality.hasProvisionalValue)
        assertTrue(after.cellular.quality.coverage.isPartial)
    }

    @Test
    fun `known zero stays zero but partial coverage never closes ranking`() = runTest {
        val store = InMemoryLedgerReadStore(meta)
        val base = submission(date, RawBytes.ZERO, emptyList(), observedAt = Instant.parse("2026-01-06T00:01:00Z"))
        store.putAccepted(base.copy(observedWindow = ObservedWindow.tracking(base.key, start)).accepted("zero-partial"))
        val engine = LedgerQueryEngine(store) { Instant.parse("2026-01-06T00:02:00Z") }
        val request = PeriodRequest(RangeKind.DAY, date, UTC_LEDGER)
        val overview = engine.overview(request)
        val ranking = engine.ranking(request)
        val detail = engine.appDetail(request, app)

        assertNotNull(overview.cellular.acceptedBytes)
        assertEquals(BigInteger.ZERO, overview.cellular.acceptedBytes!!.totalBytes)
        assertEquals(SourceStatus.OK, overview.cellular.quality.sourceStatus)
        assertFalse(overview.cellular.quality.rankingClosed)
        assertFalse(ranking.rankingComplete)
        assertFalse(detail.quality.rankingClosed)
    }

    @Test
    fun `midnight is a full day while just after midnight is a partial first day`() = runTest {
        val store = InMemoryLedgerReadStore(meta)
        val fullBase = submission(date, RawBytes(10, 0), emptyList(), observedAt = Instant.parse("2026-01-06T00:01:00Z"))
        val justAfter = Instant.parse("2026-01-05T00:00:01Z")
        val partialBase = submission(date, RawBytes(0, 10), emptyList(), transport = Transport.WIFI, observedAt = Instant.parse("2026-01-06T00:02:00Z"))
        store.putAccepted(fullBase.accepted("midnight-full"))
        store.putAccepted(partialBase.copy(observedWindow = ObservedWindow.tracking(partialBase.key, justAfter)).accepted("just-after"))
        val engine = LedgerQueryEngine(store) { Instant.parse("2026-01-06T01:00:00Z") }
        val overview = engine.overview(PeriodRequest(RangeKind.DAY, date, UTC_LEDGER))
        val windows = overview.wifi.quality.coverage.windows

        assertEquals(1, overview.cellular.quality.coverage.windows.size)
        assertFalse(overview.cellular.quality.coverage.isPartial)
        assertTrue(windows.single().isPartial)
        assertEquals(justAfter, windows.single().coverageStartUtc)
        assertEquals(CoverageWindowSource.TRACKING_START, windows.single().source)
        assertEquals(CoverageWindowSource.NATURAL_CELL, overview.cellular.quality.coverage.windows.single().source)
    }

    @Test
    fun `pre enablement day remains unknown and is never filled with zero`() = runTest {
        val store = InMemoryLedgerReadStore(meta)
        val base = submission(date, RawBytes(40, 0), emptyList(), observedAt = Instant.parse("2026-01-06T00:01:00Z"))
        store.putAccepted(base.copy(observedWindow = ObservedWindow.tracking(base.key, start)).accepted("partial"))
        val engine = LedgerQueryEngine(store) { afterHistory }
        val before = engine.overview(PeriodRequest(RangeKind.DAY, date.minusDays(1), UTC_LEDGER))

        assertNull(before.cellular.acceptedBytes)
        assertNull(before.cellular.provisionalBytes)
        assertEquals(CoverageStatus.UNKNOWN, before.cellular.quality.coverageStatus)
        assertFalse(before.cellular.quality.coverage.isPartial)
    }

    @Test
    fun `closed historical day never absorbs the next days provisional coverage`() = runTest {
        val store = InMemoryLedgerReadStore(meta)
        val closed = submission(date, RawBytes(40, 0), emptyList(), observedAt = Instant.parse("2026-01-06T00:01:00Z"))
        store.putAccepted(closed.copy(observedWindow = ObservedWindow.tracking(closed.key, start)).accepted("closed-partial"))
        val asOf = Instant.parse("2026-01-06T00:30:00Z")
        val nextDate = date.plusDays(1)
        val open = submission(nextDate, RawBytes(7, 0), emptyList(), recordClass = RecordClass.PROVISIONAL, observedAt = asOf)
        store.putProvisional(open.copy(observedWindow = ObservedWindow.open(open.key, nextDate.atStartOfDay(ZoneOffset.UTC).toInstant(), asOf)).provisional("next-open"))
        val engine = LedgerQueryEngine(store) { asOf }

        val yesterday = engine.overview(PeriodRequest(RangeKind.DAY, date, UTC_LEDGER))
        assertEquals(BigInteger.valueOf(40), yesterday.cellular.acceptedBytes!!.totalBytes)
        assertNull(yesterday.cellular.provisionalBytes)
        assertFalse(yesterday.cellular.quality.hasProvisionalValue)
        assertEquals(1, yesterday.cellular.quality.coverage.windows.size)
        assertEquals(date, yesterday.cellular.quality.coverage.windows.single().nominalStartUtc.atZone(ZoneOffset.UTC).toLocalDate())

        val all = engine.overview(PeriodRequest(RangeKind.ALL, nextDate, UTC_LEDGER))
        assertEquals(BigInteger.valueOf(40), all.cellular.acceptedBytes!!.totalBytes)
        assertEquals(BigInteger.valueOf(7), all.cellular.provisionalBytes!!.totalBytes)
        assertTrue(all.cellular.quality.hasProvisionalValue)
        assertEquals(2, all.cellular.quality.coverage.windows.size)
    }
}
