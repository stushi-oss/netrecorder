package dev.trafficlight.ledger.android

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import dev.trafficlight.ledger.data.LedgerDatabase
import dev.trafficlight.ledger.data.RoomLedgerRepository
import dev.trafficlight.ledger.model.AttributionKind
import dev.trafficlight.ledger.model.Consistency
import dev.trafficlight.ledger.model.CoverageStatus
import dev.trafficlight.ledger.model.CoverageWindowSource
import dev.trafficlight.ledger.model.Grain
import dev.trafficlight.ledger.model.LedgerId
import dev.trafficlight.ledger.model.LedgerMeta
import dev.trafficlight.ledger.model.LedgerQueryEngine
import dev.trafficlight.ledger.model.PeriodRequest
import dev.trafficlight.ledger.model.RangeKind
import dev.trafficlight.ledger.model.RawBytes
import dev.trafficlight.ledger.model.RawComponent
import dev.trafficlight.ledger.model.SourceStatus
import dev.trafficlight.ledger.model.Transport
import dev.trafficlight.ledger.model.Trigger
import dev.trafficlight.ledger.model.WeekStart
import java.math.BigInteger
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class HarvestCoordinatorFakeTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private lateinit var database: LedgerDatabase
    private lateinit var repository: RoomLedgerRepository
    private val id = LedgerId("capture-test")
    private val enabled = Instant.parse("2026-01-01T10:00:00Z")
    private val now = Instant.parse("2026-01-01T11:05:00Z")
    private val meta = LedgerMeta(id, enabled, ZoneOffset.UTC, 2, 2, WeekStart.MONDAY)
    private val partialMeta = LedgerMeta(id, Instant.parse("2026-01-01T12:00:00Z"), ZoneOffset.UTC, 2, 2, WeekStart.MONDAY)

    @Before
    fun setUp() = runBlocking {
        database = LedgerDatabase.inMemory(context)
        repository = RoomLedgerRepository(database)
        repository.initializeLedger(meta)
    }

    @After
    fun tearDown() = database.close()

    @Test
    fun `repeated foreground triggers are idempotent and only replace on distinct facts`() = runBlocking {
        val gateway = FakeGateway { device(150, 70) to uid(150, 70) }
        val journal = MemoryHarvestJournal()
        val coordinator = coordinator(gateway, Access(true), journal)

        val first = coordinator.harvest(HarvestRequest(Trigger.MANUAL))
        val rowsAfterFirst = repository.rowCounts()
        val second = coordinator.harvest(HarvestRequest(Trigger.FOREGROUND))

        assertEquals(HarvestOutcome.COMPLETE, first.outcome)
        assertEquals(2, first.canonicalInserted)
        assertEquals(HarvestOutcome.COMPLETE, second.outcome)
        assertEquals(2, second.idempotent)
        assertEquals(rowsAfterFirst.revisions, repository.rowCounts().revisions)
        assertEquals(rowsAfterFirst.canonicalCells, repository.rowCounts().canonicalCells)
        assertEquals(4, repository.rowCounts().attempts)
        assertTrue(journal.recorded.any { it is HarvestResultEvent })
        assertTrue(journal.recorded.any { it is HarvestObservationEvent && it.commit == "idempotent" })
        val cell = repository.acceptedCells(id, enabled, now).first()
        val attribution = cell.attributions.single()
        assertEquals(AttributionKind.APP, attribution.kind)
        assertEquals(10_001, cell.components!!.single().rawUid)
        assertEquals(0, cell.reconciliation.difference!!.totalBytes.signum())

        val changed = coordinator(
            FakeGateway { device(170, 75) to uid(170, 75) },
            Access(true),
            journal,
            clockInstant = now.plusSeconds(1),
        )
            .harvest(HarvestRequest(Trigger.FOREGROUND))
        assertEquals(2, changed.canonicalReplaced)
        val latest = repository.acceptedCells(id, enabled, now).first()
        assertEquals(245L, latest.deviceBytes!!.totalBytes.toLong())
    }

    @Test
    fun `permission denial writes no zero and recovery clears gaps with actual evidence`() = runBlocking {
        val gateway = FakeGateway { device(150, 70) to uid(150, 70) }
        val journal = MemoryHarvestJournal()
        val denied = coordinator(gateway, Access(false), journal).harvest(HarvestRequest(Trigger.MANUAL))

        assertEquals(HarvestOutcome.DENIED, denied.outcome)
        assertEquals(0, gateway.calls.size)
        assertEquals(2, denied.attemptsOnly)
        assertEquals(2, denied.gapsSubmitted)
        assertTrue(repository.acceptedCells(id, enabled, now).isEmpty())
        assertEquals(2, repository.coverageGaps(id, enabled, now).size)

        val recovered = coordinator(gateway, Access(true), journal).harvest(HarvestRequest(Trigger.MANUAL))
        assertEquals(HarvestOutcome.COMPLETE, recovered.outcome)
        assertEquals(2, recovered.canonicalInserted)
        assertTrue(repository.acceptedCells(id, enabled, now).all { it.sourceStatus == SourceStatus.OK })
        assertTrue(repository.coverageGaps(id, enabled, now).isEmpty())
        assertTrue(gateway.calls.all { it.transport in Transport.entries })
    }

    @Test
    fun `uid greater conflict retries only bounded times and preserves signed diff as partial`() = runBlocking {
        val gateway = FakeGateway { device(100, 50) to uid(150, 100) }
        val journal = MemoryHarvestJournal()
        val report = coordinator(
            gateway,
            Access(true),
            journal,
            CapturePolicy(
                maxCellsPerRun = 2,
                maxAttemptsPerCell = 2,
                retryDelayMs = 0,
                recentRecheckHours = 0,
                recentRecheckDays = 0,
                includeCurrentProvisional = false,
            ),
        ).harvest(HarvestRequest(Trigger.MANUAL))

        assertEquals(HarvestOutcome.PARTIAL, report.outcome)
        assertEquals(4, gateway.calls.size)
        assertEquals(4, report.observations)
        val canonical = repository.acceptedCells(id, enabled, now)
        assertEquals(2, canonical.size)
        canonical.forEach {
            assertEquals(SourceStatus.PARTIAL, it.sourceStatus)
            assertEquals(CoverageStatus.REPORTED, it.coverageStatus)
            assertEquals(Consistency.UID_GREATER_CONFLICT, it.consistency)
            assertEquals(BigInteger.valueOf(-50), it.differenceTxBytes)
            assertEquals(BigInteger.valueOf(-50), it.differenceRxBytes)
            assertEquals(-100L, it.reconciliation.difference!!.totalBytes.toLong())
        }
        assertTrue(repository.coverageGaps(id, enabled, now).any { it.reason == "capture:conflict_retry_exhausted" && !it.mayBeRecoveredBySystem })
    }

    @Test
    fun `query error is an attempt and a gap until a later successful query`() = runBlocking {
        val failing = FakeGateway {
            QueryOutcome.Error<RawBytes>("injected device failure") to QueryOutcome.Error<UidSample>("injected uid failure")
        }
        val journal = MemoryHarvestJournal()
        val policy = CapturePolicy(
            maxCellsPerRun = 2,
            maxAttemptsPerCell = 1,
            retryDelayMs = 0,
            recentRecheckHours = 0,
            recentRecheckDays = 0,
            includeCurrentProvisional = false,
        )
        val failed = coordinator(failing, Access(true), journal, policy).harvest(HarvestRequest(Trigger.MANUAL))
        assertEquals(HarvestOutcome.ERROR, failed.outcome)
        assertEquals(2, failed.attemptsOnly)
        assertEquals(4, failed.gapsSubmitted)
        assertTrue(repository.acceptedCells(id, enabled, now).isEmpty())
        assertEquals(4, repository.coverageGaps(id, enabled, now).size)

        val ok = FakeGateway { device(150, 70) to uid(150, 70) }
        val recovered = coordinator(ok, Access(true), journal, policy).harvest(HarvestRequest(Trigger.MANUAL))
        assertEquals(HarvestOutcome.COMPLETE, recovered.outcome)
        assertTrue(repository.coverageGaps(id, enabled, now).isEmpty())
    }

    @Test
    fun `wall clock regression records an attempt without querying or rewriting old values`() = runBlocking {
        val gateway = FakeGateway { device(150, 70) to uid(150, 70) }
        val journal = MemoryHarvestJournal()
        val coordinator = HarvestCoordinator(
            meta,
            repository,
            repository,
            gateway,
            Access(true),
            fixedInventory(),
            journal,
            MemoryHarvestCheckpointStore(now.plusSeconds(600)),
            CapturePolicy(recentRecheckHours = 0, recentRecheckDays = 0, includeCurrentProvisional = false),
            Clock.fixed(now, ZoneOffset.UTC),
            RetrySleeper { },
        )
        val result = coordinator.harvest(HarvestRequest(Trigger.WORKER))
        assertEquals(HarvestOutcome.CLOCK_REGRESSION, result.outcome)
        assertTrue(gateway.calls.isEmpty())
        assertTrue(repository.acceptedCells(id, enabled, now.plusSeconds(3600)).isEmpty())
        assertTrue(repository.coverageGaps(id, enabled, now.plusSeconds(3600)).all { it.reason == "capture:wall_clock_regression" })
        assertNotNull(journal.recorded.lastOrNull() as? HarvestResultEvent)
        assertFalse(journal.recorded.any { it is HarvestObservationEvent && it.commit == "inserted:ACCEPTED" })
    }

    @Test
    fun `open first day becomes one accepted partial day on the next midnight and stays idempotent`() = runBlocking {
        val local = partialHarvestSample()
        try {
            val beforeMidnight = Instant.parse("2026-01-01T20:00:00Z")
            val afterMidnight = Instant.parse("2026-01-02T00:05:00Z")
            val gateway = FakeGateway { device(150, 70) to uid(150, 70) }
            val journal = MemoryHarvestJournal()
            val opening = partialCoordinator(
                local.second, local.first, gateway, Access(true), journal, beforeMidnight,
                CapturePolicy(
                    maxCellsPerRun = 1, maxAttemptsPerCell = 1, retryDelayMs = 0,
                    recentRecheckHours = 0, recentRecheckDays = 0, includeCurrentProvisional = true,
                ),
            ).harvest(HarvestRequest(Trigger.MANUAL))
            assertEquals(HarvestOutcome.COMPLETE, opening.outcome)
            val provisionalDay = local.second.provisionalCells(id, partialMeta.enabledAtUtc, afterMidnight)
                .single { it.key.grain == Grain.DAY && it.key.transport == Transport.CELLULAR }
            val provisionalCoverage = provisionalDay.observedWindow
            assertEquals(partialMeta.enabledAtUtc, provisionalCoverage.coverageStartUtc)
            assertEquals(beforeMidnight, provisionalCoverage.coverageEndUtcExclusive)
            assertEquals(CoverageWindowSource.OPEN_TRACKING, provisionalCoverage.source)
            val provisionalQuery = LedgerQueryEngine(local.second) { beforeMidnight }
                .overview(PeriodRequest(RangeKind.DAY, java.time.LocalDate.of(2026, 1, 1), id))
            assertTrue(provisionalQuery.cellular.acceptedBytes == null || provisionalQuery.cellular.acceptedBytes == BigInteger.ZERO)
            assertEquals(BigInteger.valueOf(220), provisionalQuery.cellular.provisionalBytes!!.totalBytes)
            assertTrue(provisionalQuery.cellular.quality.hasProvisionalValue)

            val policy = CapturePolicy(
                maxCellsPerRun = 32, maxAttemptsPerCell = 1, retryDelayMs = 0,
                recentRecheckHours = 0, recentRecheckDays = 2, includeCurrentProvisional = false,
            )
            val closing = partialCoordinator(local.second, local.first, gateway, Access(true), journal, afterMidnight, policy)
                .harvest(HarvestRequest(Trigger.WORKER))
            assertEquals(HarvestOutcome.COMPLETE, closing.outcome)
            val acceptedDay = local.second.acceptedCells(id, partialMeta.enabledAtUtc.minusMillis(1), afterMidnight)
                .filter { it.key.grain == Grain.DAY }
            assertEquals(2, acceptedDay.size)
            acceptedDay.forEach { day ->
                assertEquals(partialMeta.enabledAtUtc, day.observedWindow.coverageStartUtc)
                assertEquals(Instant.parse("2026-01-02T00:00:00Z"), day.observedWindow.coverageEndUtcExclusive)
                assertEquals(CoverageWindowSource.TRACKING_START, day.observedWindow.source)
                assertEquals(SourceStatus.OK, day.sourceStatus)
                assertEquals(RawBytes(150, 70), day.deviceBytes)
            }
            assertTrue(local.second.provisionalCells(id, partialMeta.enabledAtUtc.minusMillis(1), afterMidnight).none { it.key.grain == Grain.DAY })
            val engine = LedgerQueryEngine(local.second) { afterMidnight }
            val dayWindow = engine.resolve(PeriodRequest(RangeKind.DAY, java.time.LocalDate.of(2026, 1, 1), id))
            val day = engine.overview(dayWindow)
            assertEquals(BigInteger.valueOf(220), day.cellular.acceptedBytes!!.totalBytes)
            assertTrue(day.cellular.quality.coverage.isPartial)
            assertEquals(partialMeta.enabledAtUtc, day.cellular.quality.coverage.partialWindows.single().coverageStartUtc)

            val rowsBeforeRepeat = local.second.rowCounts()
            val pending = CapturePlanner(partialMeta, policy).plan(afterMidnight, local.second).candidates
            val repeated = partialCoordinator(local.second, local.first, gateway, Access(true), journal, afterMidnight, policy)
                .harvest(HarvestRequest(Trigger.FOREGROUND))
            assertEquals(HarvestOutcome.COMPLETE, repeated.outcome)
            assertEquals(2, repeated.idempotent)
            assertEquals("opening=$opening closing=$closing repeat=$repeated pending=$pending", rowsBeforeRepeat.revisions, local.second.rowCounts().revisions)
            assertEquals(rowsBeforeRepeat.canonicalCells, local.second.rowCounts().canonicalCells)
            val history = engine.overview(PeriodRequest(RangeKind.ALL, java.time.LocalDate.of(2026, 1, 2), id))
            assertEquals(BigInteger.valueOf(220), history.cellular.acceptedBytes!!.totalBytes)
            assertEquals(partialMeta.enabledAtUtc, history.period.startUtc)
        } finally {
            local.first.close()
        }
    }

    @Test
    fun `partial first day denial and query error retain gaps and later accept actual evidence`() = runBlocking {
        val local = partialHarvestSample()
        try {
            val afterMidnight = Instant.parse("2026-01-02T00:05:00Z")
            val policy = CapturePolicy(
                maxCellsPerRun = 24, maxAttemptsPerCell = 1, retryDelayMs = 0,
                recentRecheckHours = 0, recentRecheckDays = 0, includeCurrentProvisional = false,
            )
            val journals = MemoryHarvestJournal()
            val failedGateway = FakeGateway {
                QueryOutcome.Error<RawBytes>("first-day injected failure") to QueryOutcome.Error<UidSample>("first-day injected failure")
            }
            val denied = partialCoordinator(local.second, local.first, failedGateway, Access(false), journals, afterMidnight, policy)
                .harvest(HarvestRequest(Trigger.MANUAL))
            assertEquals(HarvestOutcome.DENIED, denied.outcome)
            assertEquals(0, failedGateway.calls.size)
            assertTrue(local.second.acceptedCells(id, partialMeta.enabledAtUtc.minusMillis(1), afterMidnight).isEmpty())
            val deniedDayGaps = local.second.coverageGaps(id, partialMeta.enabledAtUtc, afterMidnight)
                .filter { it.startUtc == partialMeta.enabledAtUtc && it.endUtcExclusive == Instant.parse("2026-01-02T00:00:00Z") }
            assertEquals(2, deniedDayGaps.size)
            assertTrue(deniedDayGaps.all { it.reason == "capture:permission_denied" && it.mayBeRecoveredBySystem })

            val failed = partialCoordinator(local.second, local.first, failedGateway, Access(true), journals, afterMidnight, policy)
                .harvest(HarvestRequest(Trigger.MANUAL))
            assertEquals(HarvestOutcome.ERROR, failed.outcome)
            assertTrue(local.second.acceptedCells(id, partialMeta.enabledAtUtc.minusMillis(1), afterMidnight).isEmpty())
            val errorDayGaps = local.second.coverageGaps(id, partialMeta.enabledAtUtc, afterMidnight)
                .filter { it.startUtc == partialMeta.enabledAtUtc && it.endUtcExclusive == Instant.parse("2026-01-02T00:00:00Z") }
            assertEquals(6, errorDayGaps.size)
            assertTrue(errorDayGaps.all { it.mayBeRecoveredBySystem })

            val successGateway = FakeGateway { device(150, 70) to uid(150, 70) }
            val recovered = partialCoordinator(local.second, local.first, successGateway, Access(true), journals, afterMidnight, policy)
                .harvest(HarvestRequest(Trigger.WORKER))
            assertEquals(HarvestOutcome.COMPLETE, recovered.outcome)
            assertEquals(2, local.second.acceptedCells(id, partialMeta.enabledAtUtc.minusMillis(1), afterMidnight).count { it.key.grain == Grain.DAY })
            assertEquals(
                0,
                local.second.coverageGaps(id, partialMeta.enabledAtUtc, Instant.parse("2026-01-02T00:00:00Z")).size,
            )
            assertEquals(
                partialMeta.enabledAtUtc,
                local.second.acceptedCells(id, partialMeta.enabledAtUtc.minusMillis(1), afterMidnight)
                    .first { it.key.grain == Grain.DAY }.observedWindow.coverageStartUtc,
            )
        } finally {
            local.first.close()
        }
    }

    @Test
    fun `partial first day conflict keeps the observed device total but never upgrades quality`() = runBlocking {
        val local = partialHarvestSample()
        try {
            val afterMidnight = Instant.parse("2026-01-02T00:05:00Z")
            val policy = CapturePolicy(
                maxCellsPerRun = 24, maxAttemptsPerCell = 2, retryDelayMs = 0,
                recentRecheckHours = 0, recentRecheckDays = 0, includeCurrentProvisional = false,
            )
            val gateway = FakeGateway { device(100, 50) to uid(150, 100) }
            val report = partialCoordinator(local.second, local.first, gateway, Access(true), MemoryHarvestJournal(), afterMidnight, policy)
                .harvest(HarvestRequest(Trigger.WORKER))
            assertEquals(HarvestOutcome.PARTIAL, report.outcome)
            val day = local.second.acceptedCells(id, partialMeta.enabledAtUtc.minusMillis(1), afterMidnight)
                .first { it.key.grain == Grain.DAY }
            assertEquals(RawBytes(100, 50), day.deviceBytes)
            assertEquals(SourceStatus.PARTIAL, day.sourceStatus)
            assertEquals(CoverageStatus.REPORTED, day.coverageStatus)
            assertEquals(Consistency.UID_GREATER_CONFLICT, day.consistency)
            assertEquals(BigInteger.valueOf(-100), day.reconciliation.difference!!.totalBytes)
            assertTrue(local.second.coverageGaps(id, partialMeta.enabledAtUtc, afterMidnight)
                .any { it.reason == "capture:conflict_retry_exhausted" && !it.mayBeRecoveredBySystem })
            val engine = LedgerQueryEngine(local.second) { afterMidnight }
            val overview = engine.overview(PeriodRequest(RangeKind.DAY, java.time.LocalDate.of(2026, 1, 1), id))
            val ranking = engine.ranking(PeriodRequest(RangeKind.DAY, java.time.LocalDate.of(2026, 1, 1), id))
            assertEquals(BigInteger.valueOf(150), overview.cellular.acceptedBytes!!.totalBytes)
            assertEquals(SourceStatus.PARTIAL, overview.cellular.quality.sourceStatus)
            assertEquals(Consistency.UID_GREATER_CONFLICT, overview.cellular.quality.consistency)
            assertFalse(ranking.rankingComplete)
            assertTrue(ranking.rows.all { it.shareOfAcceptedDevice == null })
        } finally {
            local.first.close()
        }
    }

    private suspend fun partialHarvestSample(): Pair<LedgerDatabase, RoomLedgerRepository> {
        val database = LedgerDatabase.inMemory(context)
        val repository = RoomLedgerRepository(database)
        repository.initializeLedger(
            LedgerMeta(id, Instant.parse("2026-01-01T12:00:00Z"), ZoneOffset.UTC, 2, 2, WeekStart.MONDAY),
        )
        return database to repository
    }

    private fun partialCoordinator(
        repository: RoomLedgerRepository,
        database: LedgerDatabase,
        gateway: FakeGateway,
        access: Access,
        journal: MemoryHarvestJournal,
        clockInstant: Instant,
        policy: CapturePolicy,
    ): HarvestCoordinator {
        val partialMeta = LedgerMeta(id, Instant.parse("2026-01-01T12:00:00Z"), ZoneOffset.UTC, 2, 2, WeekStart.MONDAY)
        return HarvestCoordinator(
            partialMeta,
            repository,
            repository,
            gateway,
            access,
            fixedInventory(),
            journal,
            MemoryHarvestCheckpointStore(),
            policy,
            Clock.fixed(clockInstant, ZoneOffset.UTC),
            RetrySleeper { },
        )
    }

    private fun coordinator(
        gateway: FakeGateway,
        access: Access,
        journal: MemoryHarvestJournal,
        policy: CapturePolicy = CapturePolicy(
            maxCellsPerRun = 2,
            maxAttemptsPerCell = 1,
            retryDelayMs = 0,
            recentRecheckHours = 2,
            recentRecheckDays = 0,
            includeCurrentProvisional = false,
        ),
        clockInstant: Instant = now,
    ) = HarvestCoordinator(
        meta,
        repository,
        repository,
        gateway,
        access,
        fixedInventory(),
        journal,
        MemoryHarvestCheckpointStore(),
        policy,
        Clock.fixed(clockInstant, ZoneOffset.UTC),
        RetrySleeper { },
    )

    private fun fixedInventory(): InventoryCollector {
        val subject = IdentitySynchronizer.subjectId(0, "com.example.metered")
        return InventoryCollector {
            ResolvedInventory(
                observation = AppInventoryObservation(
                    observedAtUtc = now,
                    currentAndroidUser = 0,
                    apps = listOf(
                        VisibleApp(0, "com.example.metered", 10_001, "Metered", "pending-icon-content:test", "1", enabled.minusSeconds(86_400), now, listOf("com.example.metered")),
                    ),
                    scanSucceeded = true,
                    error = null,
                    ownerLookupFailures = 0,
                ),
                ownership = mapOf(10_001 to UidOwnership(10_001, 0, subject, "com.example.metered", enabled.minusSeconds(86_400), null)),
                identitiesRecorded = 1,
                epochsRecorded = 1,
                epochsRotated = 0,
                sharedUids = emptySet(),
            )
        }
    }

    private fun device(tx: Long, rx: Long): QueryOutcome<RawBytes> = QueryOutcome.Present(RawBytes(tx, rx))
    private fun uid(tx: Long, rx: Long): QueryOutcome<UidSample> = QueryOutcome.Present(
        UidSample(listOf(RawComponent(10_001, RawBytes(tx, rx))), bucketCount = 1),
    )

    private class Access(var granted: Boolean) : UsageAccess {
        override suspend fun isGranted(): Boolean = granted
    }

    private class FakeGateway(
        var handler: (NetworkQuery) -> Pair<QueryOutcome<RawBytes>, QueryOutcome<UidSample>>,
    ) : NetworkStatsGateway {
        val calls = mutableListOf<NetworkQuery>()
        override suspend fun query(query: NetworkQuery): TransportObservation {
            calls += query
            val (device, uid) = handler(query)
            return TransportObservation(query, null, device, 3, uid, 5)
        }
    }
}
