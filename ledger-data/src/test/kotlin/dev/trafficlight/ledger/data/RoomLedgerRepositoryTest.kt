package dev.trafficlight.ledger.data

import android.content.Context
import androidx.room3.executeSQL
import androidx.room3.useWriterConnection
import androidx.test.core.app.ApplicationProvider
import dev.trafficlight.ledger.model.AppIdentity
import dev.trafficlight.ledger.model.AttributionResolution
import dev.trafficlight.ledger.model.ConflictDecision
import dev.trafficlight.ledger.model.ConflictReason
import dev.trafficlight.ledger.model.CoverageGap
import dev.trafficlight.ledger.model.CoverageStatus
import dev.trafficlight.ledger.model.EpochId
import dev.trafficlight.ledger.model.GapId
import dev.trafficlight.ledger.model.Grain
import dev.trafficlight.ledger.model.InstallationEpoch
import dev.trafficlight.ledger.model.LedgerId
import dev.trafficlight.ledger.model.LedgerMeta
import dev.trafficlight.ledger.model.LedgerQueryEngine
import dev.trafficlight.ledger.model.ObservedWindow
import dev.trafficlight.ledger.model.PeriodRequest
import dev.trafficlight.ledger.model.PresentationSnapshot
import dev.trafficlight.ledger.model.RawBytes
import dev.trafficlight.ledger.model.RecordClass
import dev.trafficlight.ledger.model.RevisionId
import dev.trafficlight.ledger.model.RevisionState
import dev.trafficlight.ledger.model.SnapshotId
import dev.trafficlight.ledger.model.SourceStatus
import dev.trafficlight.ledger.model.SubjectId
import dev.trafficlight.ledger.model.Transport
import dev.trafficlight.ledger.model.Trigger
import dev.trafficlight.ledger.model.WeekStart
import java.math.BigInteger
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class RoomLedgerRepositoryTest {
    private lateinit var database: LedgerDatabase
    private lateinit var repository: RoomLedgerRepository
    private val context: Context get() = ApplicationProvider.getApplicationContext()

    @Before
    fun setUp() = runBlocking {
        database = LedgerDatabase.inMemory(context)
        repository = RoomLedgerRepository(database)
        repository.initializeLedger(META)
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun `metadata round trips fixed zone week start and versions`() = runBlocking {
        val meta = LedgerMeta(
            LedgerId("zone-ledger"), Instant.parse("2026-03-01T00:00:00Z"), ZoneId.of("Asia/Shanghai"), 7,
            RoomLedgerRepository.LEDGER_SCHEMA_VERSION, WeekStart.MONDAY,
        )
        val fresh = LedgerDatabase.inMemory(context)
        try {
            val repo = RoomLedgerRepository(fresh)
            repo.initializeLedger(meta)
            assertEquals(meta, repo.ledgerMeta(meta.ledgerId))
            assertTrue(runCatching { repo.initializeLedger(meta.copy(ledgerId = LedgerId("other"))) }.exceptionOrNull() is IllegalArgumentException)
        } finally {
            fresh.close()
        }
    }

    @Test
    fun `duplicate input is idempotent and later observation replaces canonical atomically`() = runBlocking {
        val date = LocalDate.of(2026, 1, 6)
        val app = ComponentSample(10_001, RawBytes(60, 0), AttributionResolution.app(10_001, SubjectId("app")))
        val original = dataSubmission(date, RawBytes(100, 0), listOf(app), observedAt = Instant.parse("2026-01-07T01:00:00Z"))
        val first = repository.submit(original) as dev.trafficlight.ledger.model.CommitResult.CanonicalInserted
        val afterFirst = repository.rowCounts()

        val repeated = repository.submit(original.copy(observedAtUtc = original.observedAtUtc.plusSeconds(20), trigger = Trigger.MANUAL, durationMs = 999))
        assertTrue(repeated is dev.trafficlight.ledger.model.CommitResult.Idempotent)
        assertEquals(first.revisionId, (repeated as dev.trafficlight.ledger.model.CommitResult.Idempotent).revisionId)
        assertEquals(afterFirst.revisions, repository.rowCounts().revisions)
        assertEquals(afterFirst.components, repository.rowCounts().components)
        assertEquals(afterFirst.canonicalCells, repository.rowCounts().canonicalCells)
        assertEquals(afterFirst.attempts + 1, repository.rowCounts().attempts)

        val corrected = original.copy(deviceBytes = RawBytes(120, 0), observedAtUtc = original.observedAtUtc.plusSeconds(30))
        val replacement = repository.submit(corrected)
        assertTrue(replacement is dev.trafficlight.ledger.model.CommitResult.CanonicalReplaced)
        assertEquals(afterFirst.revisions + 1, repository.rowCounts().revisions)
        assertEquals(1, repository.rowCounts().canonicalCells)
        val canonical = repository.acceptedCells(LEDGER_ID, original.key.startUtc, original.key.endUtcExclusive).single()
        assertEquals(BigInteger.valueOf(120), canonical.deviceBytes!!.totalBytes)
        assertEquals(RevisionState.ACCEPTED.name, database.ledgerDao().revision(first.revisionId.value)!!.state)
        assertEquals(100L, database.ledgerDao().revision(first.revisionId.value)!!.deviceTxBytes)

        val stale = original.copy(deviceBytes = RawBytes(130, 0), observedAtUtc = original.observedAtUtc.plusSeconds(10))
        val queued = repository.submit(stale) as dev.trafficlight.ledger.model.CommitResult.ConflictQueued
        assertEquals(ConflictReason.STALE_OBSERVATION, queued.reason)
        assertEquals(RevisionState.CONFLICT.name, database.ledgerDao().revision(queued.revisionId.value)!!.state)
        assertEquals(BigInteger.valueOf(120), repository.acceptedCells(LEDGER_ID, original.key.startUtc, original.key.endUtcExclusive).single().deviceBytes!!.totalBytes)

        val oldReplay = repository.submit(original.copy(observedAtUtc = original.observedAtUtc.plusSeconds(100)))
        assertTrue(oldReplay is dev.trafficlight.ledger.model.CommitResult.Idempotent)
        assertEquals(BigInteger.valueOf(120), repository.acceptedCells(LEDGER_ID, original.key.startUtc, original.key.endUtcExclusive).single().deviceBytes!!.totalBytes)
    }

    @Test
    fun `sealed cells queue late corrections until an explicit audited decision`() = runBlocking {
        val date = LocalDate.of(2026, 1, 6)
        val base = dataSubmission(date, RawBytes(100, 0), emptyList(), observedAt = Instant.parse("2026-01-07T01:00:00Z"))
        val inserted = (repository.submit(base) as dev.trafficlight.ledger.model.CommitResult.CanonicalInserted).revisionId
        assertTrue(repository.seal(LEDGER_ID, Grain.DAY, base.key.startUtc, base.key.endUtcExclusive, Transport.CELLULAR, Instant.parse("2026-01-08T00:00:00Z")))

        val late = base.copy(deviceBytes = RawBytes(130, 0), observedAtUtc = base.observedAtUtc.plusSeconds(60))
        val queued = repository.submit(late) as dev.trafficlight.ledger.model.CommitResult.ConflictQueued
        assertEquals(ConflictReason.LATE_AFTER_SEAL, queued.reason)
        assertEquals(inserted, repository.acceptedCells(LEDGER_ID, base.key.startUtc, base.key.endUtcExclusive).single().revisionId)
        assertTrue(repository.resolveConflict(queued.revisionId, ConflictDecision.ACCEPT))

        val accepted = repository.acceptedCells(LEDGER_ID, base.key.startUtc, base.key.endUtcExclusive).single()
        assertEquals(queued.revisionId, accepted.revisionId)
        assertEquals(BigInteger.valueOf(130), accepted.deviceBytes!!.totalBytes)
        assertEquals(RevisionState.ACCEPTED.name, database.ledgerDao().revision(queued.revisionId.value)!!.state)
        assertEquals(RevisionState.ACCEPTED.name, database.ledgerDao().revision(inserted.value)!!.state) // retained audit body
        assertEquals(2, repository.rowCounts().revisions)
    }

    @Test
    fun `partial day keeps its actual window through replacement and requires explicit late resolution after seal`() = runBlocking {
        val date = LocalDate.of(2026, 1, 6)
        val base = dataSubmission(date, RawBytes(100, 0), emptyList(), observedAt = Instant.parse("2026-01-07T01:00:00Z"))
        val partial = base.copy(
            observedWindow = ObservedWindow.tracking(base.key, Instant.parse("2026-01-06T12:00:00Z")),
        )
        val inserted = repository.submit(partial) as dev.trafficlight.ledger.model.CommitResult.CanonicalInserted
        val stored = repository.acceptedCells(LEDGER_ID, partial.key.startUtc, partial.key.endUtcExclusive).single()
        assertTrue(stored.observedWindow.isPartialFor(stored.key))
        assertEquals(Instant.parse("2026-01-06T12:00:00Z"), stored.observedWindow.coverageStartUtc)

        val replay = repository.submit(partial.copy(observedAtUtc = partial.observedAtUtc.plusSeconds(20), trigger = Trigger.MANUAL))
        assertTrue(replay is dev.trafficlight.ledger.model.CommitResult.Idempotent)
        val corrected = partial.copy(deviceBytes = RawBytes(120, 0), observedAtUtc = partial.observedAtUtc.plusSeconds(30))
        assertTrue(repository.submit(corrected) is dev.trafficlight.ledger.model.CommitResult.CanonicalReplaced)
        val replaced = repository.acceptedCells(LEDGER_ID, partial.key.startUtc, partial.key.endUtcExclusive).single()
        assertEquals(BigInteger.valueOf(120), replaced.deviceBytes!!.totalBytes)
        assertEquals(stored.observedWindow, replaced.observedWindow)
        assertEquals(1, repository.rowCounts().canonicalCells)
        assertTrue(repository.seal(LEDGER_ID, Grain.DAY, partial.key.startUtc, partial.key.endUtcExclusive, Transport.CELLULAR, corrected.observedAtUtc.plusSeconds(1)))
        val late = corrected.copy(deviceBytes = RawBytes(130, 0), observedAtUtc = corrected.observedAtUtc.plusSeconds(40))
        val queued = repository.submit(late) as dev.trafficlight.ledger.model.CommitResult.ConflictQueued
        assertEquals(ConflictReason.LATE_AFTER_SEAL, queued.reason)
        assertEquals(replaced.revisionId, repository.acceptedCells(LEDGER_ID, partial.key.startUtc, partial.key.endUtcExclusive).single().revisionId)
        assertTrue(repository.resolveConflict(queued.revisionId, ConflictDecision.ACCEPT))
        val resolved = repository.acceptedCells(LEDGER_ID, partial.key.startUtc, partial.key.endUtcExclusive).single()
        assertEquals(queued.revisionId, resolved.revisionId)
        assertEquals(stored.observedWindow, resolved.observedWindow)
    }

    @Test
    fun `failed canonical write rolls back the complete candidate transaction`() = runBlocking {
        database.useWriterConnection { connection ->
            connection.executeSQL("CREATE TRIGGER fail_wifi BEFORE INSERT ON canonical_cell WHEN NEW.transport = 'WIFI' BEGIN SELECT RAISE(ABORT, 'forced rollback'); END")
        }
        val candidate = dataSubmission(
            LocalDate.of(2026, 1, 6), RawBytes(10, 0),
            listOf(ComponentSample(10_001, RawBytes(10, 0), AttributionResolution.unmapped(10_001))),
            transport = Transport.WIFI,
        )
        assertTrue(runCatching { repository.submit(candidate) }.isFailure)
        assertEquals(LedgerRowCounts(0, 0, 0, 0), repository.rowCounts())

        database.useWriterConnection { connection -> connection.executeSQL("DROP TRIGGER fail_wifi") }
        assertTrue(repository.submit(candidate) is dev.trafficlight.ledger.model.CommitResult.CanonicalInserted)
        assertEquals(1, repository.rowCounts().canonicalCells)
    }

    @Test
    fun `database unique claim rejects a second submission with the same effective input`() = runBlocking {
        val dao = database.ledgerDao()
        val row = SubmissionEntity(
            submissionId = "manual-one", ledgerId = LEDGER_ID.value, recordClass = RecordClass.ACCEPTED.name,
            fingerprint = "same-fingerprint", observedAtUtc = 1, trigger = "TEST", durationMs = 1,
            sourceStatus = SourceStatus.DENIED.name, coverageStatus = CoverageStatus.UNKNOWN.name, errorSummary = null,
        )
        dao.insertSubmission(row)
        assertTrue(runCatching { dao.insertSubmission(row.copy(submissionId = "manual-two")) }.isFailure)
        assertEquals(1, dao.submissionCount())
    }

    @Test
    fun `concurrent writers leave one canonical and retain both audited revisions`() = runBlocking {
        val date = LocalDate.of(2026, 1, 6)
        val first = dataSubmission(date, RawBytes(100, 0), emptyList(), observedAt = Instant.parse("2026-01-07T01:00:00Z"))
        val second = dataSubmission(date, RawBytes(110, 0), emptyList(), observedAt = Instant.parse("2026-01-07T01:00:01Z"))
        val results = listOf(
            async(Dispatchers.Default) { repository.submit(first) },
            async(Dispatchers.Default) { repository.submit(second) },
        ).map { it.await() }

        assertTrue(results.any { it is dev.trafficlight.ledger.model.CommitResult.CanonicalInserted })
        assertTrue(results.any { it is dev.trafficlight.ledger.model.CommitResult.CanonicalReplaced || it is dev.trafficlight.ledger.model.CommitResult.ConflictQueued })
        assertEquals(1, repository.rowCounts().canonicalCells)
        assertEquals(2, repository.rowCounts().revisions)
        assertEquals(1, repository.acceptedCells(LEDGER_ID, first.key.startUtc, first.key.endUtcExclusive).size)
    }

    @Test
    fun `denied attempt is recorded without a revision or zero and gaps remain queryable`() = runBlocking {
        val denied = dataSubmission(
            LocalDate.of(2026, 1, 6), null, null,
            errorSummary = "Usage Access denied",
        ).let { submission ->
            submission.copy(
                gaps = listOf(CoverageGap(GapId("denied-gap"), LEDGER_ID, submission.key.startUtc, submission.key.endUtcExclusive, Transport.CELLULAR, "permission_denied", true, submission.observedAtUtc)),
            )
        }
        val result = repository.submit(denied)
        assertTrue(result is dev.trafficlight.ledger.model.CommitResult.AttemptOnly)
        assertEquals(1, repository.rowCounts().submissions)
        assertEquals(0, repository.rowCounts().revisions)
        assertTrue(repository.acceptedCells(LEDGER_ID, denied.key.startUtc, denied.key.endUtcExclusive).isEmpty())
        assertEquals(1, repository.coverageGaps(LEDGER_ID, denied.key.startUtc, denied.key.endUtcExclusive).size)

        val zero = dataSubmission(LocalDate.of(2026, 1, 7), RawBytes.ZERO, emptyList())
        repository.submit(zero)
        val stored = repository.acceptedCells(LEDGER_ID, zero.key.startUtc, zero.key.endUtcExclusive).single()
        assertEquals(BigInteger.ZERO, stored.deviceBytes!!.totalBytes)
        assertEquals(dev.trafficlight.ledger.model.Consistency.MATCHED, stored.consistency)
    }

    @Test
    fun `identity epochs protect UID reuse across users and presentation snapshots stay immutable`() = runBlocking {
        val old = SubjectId("old-app")
        val new = SubjectId("new-app")
        val oldIdentity = AppIdentity.application(old, 0, "example.old")
        val newIdentity = AppIdentity.application(new, 0, "example.new")
        val workIdentity = AppIdentity.application(SubjectId("work-app"), 10, "example.old")
        repository.recordIdentity(oldIdentity)
        repository.recordIdentity(newIdentity)
        repository.recordIdentity(workIdentity)
        val epochOne = InstallationEpoch(EpochId("one"), old, 0, 10_042, Instant.parse("2026-01-01T00:00:00Z"), null, 1)
        repository.recordEpoch(epochOne)
        val epochTwo = InstallationEpoch(EpochId("two"), new, 0, 10_042, Instant.parse("2026-01-05T00:00:00Z"), null, 2)
        repository.rotateEpoch(epochOne.epochId, epochTwo)
        assertEquals(Instant.parse("2026-01-05T00:00:00Z").toEpochMilli(), database.ledgerDao().epoch("one")!!.validUntilUtcExclusive)
        assertTrue(runCatching {
            runBlocking { repository.recordEpoch(epochOne.copy(epochId = EpochId("overlap"), validFromUtc = Instant.parse("2026-01-02T00:00:00Z"), mappingRevision = 3)) }
        }.isFailure)

        val first = PresentationSnapshot(SnapshotId("s1"), old, Instant.parse("2026-01-01T00:00:00Z"), "Old name", "icon-a")
        val rename = PresentationSnapshot(SnapshotId("s2"), old, Instant.parse("2026-02-01T00:00:00Z"), "New name", "icon-b")
        repository.recordPresentation(first)
        repository.recordPresentation(first)
        repository.recordPresentation(rename)
        assertEquals(listOf(first, rename), repository.presentationSnapshots(old))
        assertTrue(runCatching {
            runBlocking { repository.recordPresentation(first.copy(label = "Rewritten", observedAtUtc = first.observedAtUtc.plusSeconds(1))) }
        }.isFailure)
    }

    @Test
    fun `Room mappings drive overview trend ranking and detail from the canonical pointer`() = runBlocking {
        val app = SubjectId("room-app")
        repository.recordIdentity(AppIdentity.application(app, 0, "example.room"))
        repository.recordPresentation(PresentationSnapshot(SnapshotId("label"), app, Instant.parse("2026-01-01T00:00:00Z"), "Room App", "icon-room"))
        val date = LocalDate.of(2026, 1, 6)
        val cell = dataSubmission(
            date, RawBytes(65, 0),
            listOf(
                ComponentSample(10_001, RawBytes(60, 0), AttributionResolution.app(10_001, app)),
                ComponentSample(-5, RawBytes(2, 0), AttributionResolution.hotspot(-5)),
            ),
            observedAt = Instant.parse("2026-01-07T01:00:00Z"),
        )
        val wifi = dataSubmission(
            date, RawBytes(12, 0), listOf(ComponentSample(10_001, RawBytes(12, 0), AttributionResolution.app(10_001, app))),
            transport = Transport.WIFI, observedAt = Instant.parse("2026-01-07T01:00:01Z"),
        )
        repository.submit(cell)
        repository.submit(wifi)
        val clock = Instant.parse("2026-01-07T12:00:00Z")
        val engine = LedgerQueryEngine(repository) { clock }
        val window = engine.resolve(PeriodRequest(dev.trafficlight.ledger.model.RangeKind.WEEK, date, LEDGER_ID))
        val overview = engine.overview(window)
        val ranking = engine.ranking(window)
        val detail = engine.appDetail(window, app)

        assertEquals(BigInteger.valueOf(65), overview.cellular.acceptedBytes!!.totalBytes)
        assertEquals(BigInteger.valueOf(12), overview.wifi.acceptedBytes!!.totalBytes)
        assertEquals(3, ranking.rows.size) // app, hotspot and the 3-byte positive residual
        assertTrue(ranking.rankingComplete)
        assertEquals(BigInteger.valueOf(72), detail.total.acceptedBytes!!.totalBytes)
        assertEquals("Room App", detail.presentation.label)

        val currentDate = LocalDate.of(2026, 1, 7)
        val bounds = dev.trafficlight.ledger.model.hourWindows(currentDate, ZoneId.of("UTC")).drop(11)
        val acceptedHour = dataSubmission(currentDate, RawBytes(20, 0), emptyList(), grain = Grain.HOUR, hourStart = bounds[0].first, observedAt = clock)
        val provisionalHour = dataSubmission(currentDate, RawBytes(7, 0), emptyList(), grain = Grain.HOUR, recordClass = RecordClass.PROVISIONAL, hourStart = bounds[1].first, observedAt = clock)
        repository.submit(acceptedHour)
        repository.submit(provisionalHour)
        val current = engine.resolve(PeriodRequest(dev.trafficlight.ledger.model.RangeKind.DAY, currentDate, LEDGER_ID))
        val currentOverview = engine.overview(current)
        val currentTrend = engine.trend(current)
        assertNull(currentOverview.cellular.acceptedBytes)
        assertEquals(BigInteger.valueOf(7), currentOverview.cellular.provisionalBytes!!.totalBytes)
        assertTrue(currentTrend.finerTrendAvailable)
        assertEquals(2, currentTrend.points.size)
    }
}
