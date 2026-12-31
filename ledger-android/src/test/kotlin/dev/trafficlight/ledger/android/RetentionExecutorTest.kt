package dev.trafficlight.ledger.android

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import dev.trafficlight.ledger.data.LedgerDatabase
import dev.trafficlight.ledger.data.RoomLedgerRepository
import dev.trafficlight.ledger.model.AttributionResolution
import dev.trafficlight.ledger.model.CellKey
import dev.trafficlight.ledger.model.CellSubmission
import dev.trafficlight.ledger.model.CommitResult
import dev.trafficlight.ledger.model.CoverageStatus
import dev.trafficlight.ledger.model.Grain
import dev.trafficlight.ledger.model.LedgerId
import dev.trafficlight.ledger.model.LedgerMeta
import dev.trafficlight.ledger.model.ObservedWindow
import dev.trafficlight.ledger.model.RawBytes
import dev.trafficlight.ledger.model.RawComponent
import dev.trafficlight.ledger.model.RecordClass
import dev.trafficlight.ledger.model.RetentionAction
import dev.trafficlight.ledger.model.RetentionPolicy
import dev.trafficlight.ledger.model.RevisionId
import dev.trafficlight.ledger.model.RevisionState
import dev.trafficlight.ledger.model.SourceStatus
import dev.trafficlight.ledger.model.Transport
import dev.trafficlight.ledger.model.Trigger
import dev.trafficlight.ledger.model.WeekStart
import dev.trafficlight.ledger.model.dayWindow
import dev.trafficlight.ledger.model.hourWindows
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class RetentionExecutorTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private lateinit var database: LedgerDatabase
    private lateinit var repository: RoomLedgerRepository
    private val id = LedgerId("retention-test")
    private val day = LocalDate.of(2025, 1, 1)
    private val now = Instant.parse("2025-05-01T00:00:00Z")
    private val policy = RetentionPolicy(hourlyRetentionDays = 90, failedRevisionRetentionDays = 7)
    private val meta = LedgerMeta(id, day.atStartOfDay(ZoneOffset.UTC).toInstant(), ZoneOffset.UTC, 2, 2, WeekStart.MONDAY)

    @Before
    fun setUp() = runBlocking {
        database = LedgerDatabase.inMemory(context)
        repository = RoomLedgerRepository(database)
        repository.initializeLedger(meta)
    }

    @After
    fun tearDown() = database.close()

    @Test
    fun `explicit plan compresses only after complete day evidence and keeps day fact`() = runBlocking {
        insertCompleteDay()
        val controller = RetentionController(repository, RetentionExecutor(database, meta), meta)
        val plan = controller.plan(now, policy)
        assertEquals(1, plan.size)
        val compress = plan.single() as RetentionAction.CompressHourly
        assertEquals(24, compress.hourRevisionIds.size)
        assertEquals(
            Grain.DAY,
            repository.acceptedCells(id, meta.enabledAtUtc, now).single { it.key.grain == Grain.DAY }.key.grain,
        )
        assertEquals(25, repository.acceptedCells(id, meta.enabledAtUtc, now).size)

        val result = controller.execute(plan, now, policy)
        assertFalse(result.rejected)
        assertEquals(1, result.actionsApplied)
        assertEquals(24, result.hourRevisionsDeleted)
        val remaining = repository.acceptedCells(id, meta.enabledAtUtc, now)
        assertEquals(1, remaining.size)
        assertEquals(Grain.DAY, remaining.single().key.grain)
        assertEquals(240L, remaining.single().deviceBytes!!.totalBytes.toLong())
    }

    @Test
    fun `missing hour rejects the entire transaction and leaves all rows untouched`() = runBlocking {
        val hours = hourWindows(day, ZoneOffset.UTC)
        insertDay()
        hours.dropLast(1).forEachIndexed { index, (start, end) -> insertHour(start, end, 10, index) }
        val rowsBefore = repository.rowCounts()
        val invalidPlan = listOf(
            RetentionAction.CompressHourly(id, day, Transport.CELLULAR, hours.dropLast(1).map { RevisionId("fake-${it.first}") }),
            RetentionAction.ClearExpiredConflictBodies(listOf(RevisionId("does-not-exist"))),
        )
        val result = RetentionExecutor(database, meta).execute(invalidPlan, now, policy)
        assertTrue(result.rejected)
        assertEquals(0, result.hourRevisionsDeleted)
        assertEquals(rowsBefore, repository.rowCounts())
        assertEquals(24, repository.acceptedCells(id, meta.enabledAtUtc, now).size)
    }

    @Test
    fun `accepted partial day never plans or authorizes hourly body deletion`() = runBlocking {
        insertCompleteDay()
        val (start, end) = dayWindow(day, ZoneOffset.UTC)
        val partial = submission(
            Grain.DAY, start, end, 120, Instant.parse("2025-01-02T00:03:00Z"), 99,
        ).copy(observedWindow = ObservedWindow.tracking(CellKey(id, Grain.DAY, start, end, Transport.CELLULAR), start.plusSeconds(6 * 3_600)))
        assertTrue(repository.submit(partial) is CommitResult.CanonicalReplaced)
        val hours = repository.acceptedCells(id, meta.enabledAtUtc, now).filter { it.key.grain == Grain.HOUR }
        assertEquals(24, hours.size)
        val controller = RetentionController(repository, RetentionExecutor(database, meta), meta)
        assertTrue(controller.plan(now, policy).none { it is RetentionAction.CompressHourly })

        val rowsBefore = repository.rowCounts()
        val manual = listOf(
            RetentionAction.CompressHourly(id, day, Transport.CELLULAR, hours.map { it.revisionId }),
        )
        val result = controller.execute(manual, now, policy)
        assertTrue(result.rejected)
        assertEquals(0, result.hourRevisionsDeleted)
        assertEquals(rowsBefore, repository.rowCounts())
        assertTrue(repository.acceptedCells(id, meta.enabledAtUtc, now).any { it.key.grain == Grain.DAY && it.observedWindow.isPartialFor(it.key) })
    }

    @Test
    fun `expired conflict body is redacted while canonical and audit metadata remain`() = runBlocking {
        val observed = Instant.parse("2025-01-11T00:00:00Z")
        val accepted = submission(Grain.DAY, day.atStartOfDay(ZoneOffset.UTC).toInstant(), day.plusDays(1).atStartOfDay(ZoneOffset.UTC).toInstant(), 200, observed, 100 + 0)
        assertTrue(repository.submit(accepted) is CommitResult.CanonicalInserted)
        val staleObserved = observed.minusSeconds(100)
        val conflictSubmission = submission(Grain.DAY, accepted.key.startUtc, accepted.key.endUtcExclusive, 999, staleObserved, 1)
        val queued = repository.submit(conflictSubmission) as CommitResult.ConflictQueued
        assertTrue(repository.rowCounts().components > 0)

        val controller = RetentionController(repository, RetentionExecutor(database, meta), meta)
        val plan = controller.plan(now, policy)
        val clear = plan.single() as RetentionAction.ClearExpiredConflictBodies
        assertEquals(listOf(queued.revisionId), clear.revisionIds)
        val result = controller.execute(plan, now, policy)
        assertFalse(result.rejected)
        assertEquals(1, result.bodiesRedacted)
        val canonical = repository.acceptedCells(id, meta.enabledAtUtc, now).single()
        assertEquals(200L, canonical.deviceBytes!!.totalBytes.toLong())
        val row = database.ledgerDao().revision(queued.revisionId.value)!!
        assertEquals(RevisionState.CONFLICT.name, row.state)
        assertNull(row.deviceTxBytes)
        assertNull(row.componentTxBytes)
        assertTrue(database.ledgerDao().components(queued.revisionId.value).isEmpty())
        assertTrue(database.ledgerDao().attributions(queued.revisionId.value).isEmpty())
        // The conflict row remains as audit metadata after its monetary body is cleared.
        assertEquals(2, repository.rowCounts().revisions)
        assertTrue(repository.conflictRevisions(id).single().components == null)
    }

    private suspend fun insertCompleteDay() {
        insertDay()
        hourWindows(day, ZoneOffset.UTC).forEachIndexed { index, (start, end) ->
            insertHour(start, end, 10, index)
        }
    }

    private suspend fun insertDay() {
        val (start, end) = dayWindow(day, ZoneOffset.UTC)
        repository.submit(submission(Grain.DAY, start, end, 240, Instant.parse("2025-01-02T00:01:00Z"), 0))
    }

    private suspend fun insertHour(start: Instant, end: Instant, amount: Long, index: Int) {
        repository.submit(submission(Grain.HOUR, start, end, amount, Instant.parse("2025-01-02T00:02:00Z").plusMillis(index.toLong()), index))
    }

    private fun submission(grain: Grain, start: Instant, end: Instant, amount: Long, observed: Instant, salt: Int): CellSubmission {
        val component = RawComponent(10_001, RawBytes(amount, 0))
        val device = RawBytes(amount, 0)
        return CellSubmission(
            ledgerId = id,
            recordClass = RecordClass.ACCEPTED,
            key = CellKey(id, grain, start, end, Transport.CELLULAR),
            ledgerDay = day,
            observedAtUtc = observed,
            trigger = Trigger.TEST,
            durationMs = 1,
            sourceStatus = SourceStatus.OK,
            coverageStatus = CoverageStatus.REPORTED,
            deviceBytes = device,
            components = listOf(component),
            attributions = listOf(AttributionResolution.app(10_001, dev.trafficlight.ledger.model.SubjectId("app"))),
            attemptId = "retention-$grain-${start.toEpochMilli()}-$salt",
        )
    }
}
