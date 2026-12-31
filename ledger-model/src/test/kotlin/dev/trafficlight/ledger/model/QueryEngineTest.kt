package dev.trafficlight.ledger.model

import java.math.BigInteger
import java.time.Instant
import java.time.LocalDate
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QueryEngineTest {
    private val appA = SubjectId("app-a")
    private val appB = SubjectId("app-b")
    private val clock = Instant.parse("2026-01-07T12:00:00Z")

    private fun attributed(date: LocalDate, device: RawBytes, rows: List<Pair<Int, RawBytes>>, transport: Transport, recordClass: RecordClass, observedAt: Instant, grain: Grain = Grain.DAY): CellRevision {
        val components = rows.map { RawComponent(it.first, it.second) }
        val attrs = components.map {
            when (it.rawUid) {
                10_001 -> AttributionResolution.app(it.rawUid, appA)
                10_002 -> AttributionResolution.app(it.rawUid, appB)
                UidClassifier.UID_TETHERING -> AttributionResolution.hotspot(it.rawUid)
                10_003 -> AttributionResolution.otherUser(it.rawUid)
                10_004 -> AttributionResolution.unmapped(it.rawUid)
                else -> AttributionResolution.system(it.rawUid)
            }
        }
        val base = submissionWithAttributions(date, device, components, attrs, recordClass, transport, grain, observedAt)
        return if (recordClass == RecordClass.ACCEPTED) base.accepted() else base.provisional()
    }

    @Test
    fun `device greater reconciliation closes ranking with residual and known shares`() = runTest {
        val store = InMemoryLedgerReadStore(testMeta())
        val rev = attributed(
            LocalDate.of(2026, 1, 5), RawBytes(100, 0),
            listOf(10_001 to RawBytes(60, 0), 10_002 to RawBytes(20, 0), UidClassifier.UID_TETHERING to RawBytes(10, 0), 10_003 to RawBytes(5, 0), 10_004 to RawBytes(0, 0)),
            Transport.CELLULAR, RecordClass.ACCEPTED, clock,
        )
        store.putAccepted(rev)
        store.putAccepted(attributed(LocalDate.of(2026, 1, 5), RawBytes.ZERO, emptyList(), Transport.WIFI, RecordClass.ACCEPTED, clock))
        val engine = LedgerQueryEngine(store) { clock }
        val week = engine.resolve(PeriodRequest(RangeKind.WEEK, LocalDate.of(2026, 1, 5), UTC_LEDGER))
        val ranking = engine.ranking(week)

        assertTrue(ranking.rankingComplete)
        assertEquals(BigInteger.valueOf(100), ranking.acceptedDeviceTotal!!.totalBytes)
        assertEquals(5, ranking.rows.size) // two apps, hotspot, other user and combined residual/unmapped
        val appRow = ranking.rows.single { it.subject == RankSubject(SubjectKind.APPLICATION, appA) }
        assertEquals(BigInteger.valueOf(60), appRow.acceptedCellular!!.totalBytes)
        assertEquals(0, appRow.shareOfAcceptedDevice!!.compareTo(java.math.BigDecimal("0.60000000")))
        val residual = ranking.rows.single { it.subject.kind == SubjectKind.UNATTRIBUTED }
        assertEquals(BigInteger.valueOf(5), residual.acceptedCellular!!.totalBytes)
        assertEquals(BigInteger.valueOf(100), ranking.rows.fold(BigInteger.ZERO) { sum, row -> sum + row.acceptedCellular!!.totalBytes })
    }

    @Test
    fun `conflict and partial never claim complete ranking or shares and keep device value`() = runTest {
        val store = InMemoryLedgerReadStore(testMeta())
        val conflict = attributed(
            LocalDate.of(2026, 1, 5), RawBytes(90, 0), listOf(10_001 to RawBytes(100, 0)),
            Transport.CELLULAR, RecordClass.ACCEPTED, clock,
        )
        store.putAccepted(conflict)
        val partialBase = submission(LocalDate.of(2026, 1, 5), RawBytes(40, 0), null, transport = Transport.WIFI, source = SourceStatus.PARTIAL)
        store.putAccepted(partialBase.accepted("partial"))
        val engine = LedgerQueryEngine(store) { clock }
        val week = engine.resolve(PeriodRequest(RangeKind.WEEK, LocalDate.of(2026, 1, 5), UTC_LEDGER))
        val ranking = engine.ranking(week)
        val overview = engine.overview(week)

        assertEquals(BigInteger.valueOf(90), ranking.acceptedDeviceCellular!!.totalBytes)
        assertFalse(ranking.rankingComplete)
        assertTrue(ranking.rows.all { it.shareOfAcceptedDevice == null })
        assertEquals(Consistency.UID_GREATER_CONFLICT, overview.cellular.quality.consistency)
        assertEquals(BigInteger.valueOf(40), overview.wifi.acceptedBytes!!.totalBytes)
        assertNull(overview.wifi.quality.consistency.takeIf { it != Consistency.NOT_ASSESSABLE })
        assertEquals(SourceStatus.PARTIAL, overview.wifi.quality.sourceStatus)
    }

    @Test
    fun `unknown never displays zero and a successful zero is explicit`() = runTest {
        val store = InMemoryLedgerReadStore(testMeta())
        val engine = LedgerQueryEngine(store) { clock }
        val request = PeriodRequest(RangeKind.DAY, LocalDate.of(2026, 1, 7), UTC_LEDGER)
        val empty = engine.overview(request)

        assertNull(empty.cellular.acceptedBytes)
        assertNull(empty.cellular.provisionalBytes)
        assertEquals(CoverageStatus.UNKNOWN, empty.cellular.quality.coverageStatus)

        store.putAccepted(submission(LocalDate.of(2026, 1, 5), RawBytes.ZERO, emptyList()).accepted("zero"))
        val known = engine.overview(engine.resolve(PeriodRequest(RangeKind.DAY, LocalDate.of(2026, 1, 5), UTC_LEDGER)))
        assertNotNull(known.cellular.acceptedBytes)
        assertEquals(BigInteger.ZERO, known.cellular.acceptedBytes!!.totalBytes)
        assertEquals(Consistency.MATCHED, known.cellular.quality.consistency)
        assertTrue(known.cellular.quality.rankingClosed)
    }

    @Test
    fun `accepted and provisional are separate and hour trend never double counts day total`() = runTest {
        val store = InMemoryLedgerReadStore(testMeta())
        val date = LocalDate.of(2026, 1, 7)
        val hours = hourWindows(date, java.time.ZoneOffset.UTC).drop(11).take(2)
        fun hourly(start: Instant, end: Instant, device: Long, kind: RecordClass, hour: Int): CellRevision {
            val base = submission(date, RawBytes(device, 0), emptyList(), grain = Grain.HOUR, recordClass = kind, observedAt = clock)
            val key = CellKey(UTC_LEDGER, Grain.HOUR, start, end, Transport.CELLULAR)
            val changed = base.copy(key = key, observedWindow = ObservedWindow.natural(key))
            return if (kind == RecordClass.ACCEPTED) changed.accepted("a$hour") else changed.provisional("p$hour")
        }
        store.putAccepted(hourly(hours[0].first, hours[0].second, 20, RecordClass.ACCEPTED, 0))
        store.putProvisional(hourly(hours[1].first, hours[1].second, 7, RecordClass.PROVISIONAL, 1))
        val day = submission(date, RawBytes(20, 0), emptyList(), recordClass = RecordClass.ACCEPTED, observedAt = clock).accepted("day")
        store.putAccepted(day)
        val engine = LedgerQueryEngine(store) { clock }
        val window = engine.resolve(PeriodRequest(RangeKind.DAY, date, UTC_LEDGER))
        val overview = engine.overview(window)
        val trend = engine.trend(window)

        assertEquals(BigInteger.valueOf(20), overview.cellular.acceptedBytes!!.totalBytes)
        assertEquals(BigInteger.valueOf(7), overview.cellular.provisionalBytes!!.totalBytes)
        assertEquals(BigInteger.valueOf(27), overview.cellular.acceptedBytes!!.totalBytes + overview.cellular.provisionalBytes!!.totalBytes)
        assertTrue(trend.finerTrendAvailable)
        assertEquals(2, trend.points.size)
        assertEquals(BigInteger.valueOf(20), trend.points[0].cellular.acceptedBytes!!.totalBytes)
        assertEquals(BigInteger.valueOf(7), trend.points[1].cellular.provisionalBytes!!.totalBytes)
    }

    @Test
    fun `compressed old day keeps accepted overview but returns no fabricated hourly trend`() = runTest {
        val store = InMemoryLedgerReadStore(testMeta())
        val date = LocalDate.of(2026, 1, 5)
        store.putAccepted(submission(date, RawBytes(45, 0), emptyList()).accepted("old-day"))
        val engine = LedgerQueryEngine(store) { clock }
        val window = engine.resolve(PeriodRequest(RangeKind.DAY, date, UTC_LEDGER))
        val overview = engine.overview(window)
        val trend = engine.trend(window)

        assertEquals(BigInteger.valueOf(45), overview.cellular.acceptedBytes!!.totalBytes)
        assertFalse(trend.finerTrendAvailable)
        assertTrue(trend.points.isEmpty())
    }

    @Test
    fun `stale provisional pointer is never presented as a current temporary value`() = runTest {
        val store = InMemoryLedgerReadStore(testMeta())
        val yesterday = LocalDate.of(2026, 1, 6)
        store.putProvisional(submission(yesterday, RawBytes(9, 0), emptyList(), recordClass = RecordClass.PROVISIONAL).provisional("stale"))
        val engine = LedgerQueryEngine(store) { clock }
        val past = engine.resolve(PeriodRequest(RangeKind.DAY, yesterday, UTC_LEDGER))

        assertNull(engine.overview(past).cellular.provisionalBytes)
    }

    @Test
    fun `year trend rolls up days by calendar month and never fills missing months`() = runTest {
        val store = InMemoryLedgerReadStore(testMeta())
        store.putAccepted(submission(LocalDate.of(2026, 1, 2), RawBytes(10, 0), emptyList()).accepted("jan1"))
        store.putAccepted(submission(LocalDate.of(2026, 1, 3), RawBytes(15, 0), emptyList()).accepted("jan2"))
        store.putAccepted(submission(LocalDate.of(2026, 3, 4), RawBytes(25, 0), emptyList()).accepted("mar"))
        store.putAccepted(submission(LocalDate.of(2026, 3, 4), RawBytes(999, 0), emptyList(), grain = Grain.HOUR).accepted("hour-ignored"))
        val engine = LedgerQueryEngine(store) { Instant.parse("2026-04-01T00:00:00Z") }
        val window = engine.resolve(PeriodRequest(RangeKind.YEAR, LocalDate.of(2026, 1, 1), UTC_LEDGER))
        val trend = engine.trend(window)

        assertEquals(TrendGrain.MONTH, trend.grain)
        assertEquals(listOf(Instant.parse("2026-01-01T00:00:00Z"), Instant.parse("2026-03-01T00:00:00Z")), trend.points.map { it.startUtc })
        assertEquals(BigInteger.valueOf(25), trend.points[0].cellular.acceptedBytes!!.totalBytes)
        assertEquals(BigInteger.valueOf(25), trend.points[1].cellular.acceptedBytes!!.totalBytes)
    }

    @Test
    fun `app detail shares frozen window, separates composition, and uses historical snapshot`() = runTest {
        val store = InMemoryLedgerReadStore(testMeta())
        val date = LocalDate.of(2026, 1, 5)
        store.putAccepted(attributed(date, RawBytes(65, 0), listOf(10_001 to RawBytes(60, 0), UidClassifier.UID_TETHERING to RawBytes(5, 0)), Transport.CELLULAR, RecordClass.ACCEPTED, clock))
        store.putAccepted(attributed(date, RawBytes(12, 0), listOf(10_001 to RawBytes(12, 0)), Transport.WIFI, RecordClass.ACCEPTED, clock))
        store.addSnapshot(PresentationSnapshot(SnapshotId("old"), appA, Instant.parse("2026-01-01T00:00:00Z"), "Old label", "icon-old"))
        store.addSnapshot(PresentationSnapshot(SnapshotId("new"), appA, Instant.parse("2026-02-01T00:00:00Z"), "New label", "icon-new"))
        val engine = LedgerQueryEngine(store) { clock }
        val window = engine.resolve(PeriodRequest(RangeKind.WEEK, date, UTC_LEDGER))
        val detail = engine.appDetail(window, appA)

        assertEquals(window, detail.period)
        assertEquals(BigInteger.valueOf(72), detail.total.acceptedBytes!!.totalBytes)
        assertEquals(BigInteger.valueOf(60), detail.composition.single { it.transport == Transport.CELLULAR }.acceptedBytes!!.totalBytes)
        assertEquals(BigInteger.valueOf(12), detail.composition.single { it.transport == Transport.WIFI }.acceptedBytes!!.totalBytes)
        assertEquals("Old label", detail.presentation.label)
        assertEquals("icon-old", detail.presentation.iconKey)
        assertNull(detail.trend.points.firstOrNull()?.cellular?.provisionalBytes)
    }

    @Test
    fun `ALL honors backfill before enable time and gaps remain explicit`() = runTest {
        val store = InMemoryLedgerReadStore(testMeta())
        val old = LocalDate.of(2025, 10, 1)
        val oldDay = submission(old, RawBytes(33, 0), emptyList(), observedAt = Instant.parse("2025-10-02T00:00:00Z")).accepted("backfill")
        store.putAccepted(oldDay)
        val gap = CoverageGap(GapId("gap"), UTC_LEDGER, Instant.parse("2025-09-30T00:00:00Z"), Instant.parse("2025-10-01T00:00:00Z"), Transport.CELLULAR, "retention", false, clock)
        store.addGap(gap)
        val engine = LedgerQueryEngine(store) { clock }
        val window = engine.resolve(PeriodRequest(RangeKind.ALL, LocalDate.of(2026, 1, 7), UTC_LEDGER))
        val overview = engine.overview(window)

        assertEquals(Instant.parse("2025-09-30T00:00:00Z"), window.startUtc)
        assertEquals(BigInteger.valueOf(33), overview.cellular.acceptedBytes!!.totalBytes)
        assertFalse(overview.cellular.quality.rankingClosed)
        assertEquals(1, overview.cellular.quality.gapCount)
        assertEquals(1, overview.gaps.size)
    }
}
