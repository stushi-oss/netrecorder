package dev.trafficlight.ledger.android

import dev.trafficlight.ledger.model.AttributionResolution
import dev.trafficlight.ledger.model.CellKey
import dev.trafficlight.ledger.model.CellRevision
import dev.trafficlight.ledger.model.CellSubmission
import dev.trafficlight.ledger.model.CoverageStatus
import dev.trafficlight.ledger.model.Grain
import dev.trafficlight.ledger.model.InMemoryLedgerReadStore
import dev.trafficlight.ledger.model.LedgerId
import dev.trafficlight.ledger.model.LedgerMeta
import dev.trafficlight.ledger.model.ObservedWindow
import dev.trafficlight.ledger.model.RawBytes
import dev.trafficlight.ledger.model.RawComponent
import dev.trafficlight.ledger.model.RecordClass
import dev.trafficlight.ledger.model.RevisionId
import dev.trafficlight.ledger.model.SourceStatus
import dev.trafficlight.ledger.model.SubmissionId
import dev.trafficlight.ledger.model.Transport
import dev.trafficlight.ledger.model.Trigger
import dev.trafficlight.ledger.model.WeekStart
import dev.trafficlight.ledger.model.dayWindow
import dev.trafficlight.ledger.model.hourWindows
import java.time.Instant
import java.time.Duration
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CapturePlannerTest {
    private val id = LedgerId("planner")
    private val zone = ZoneId.of("Asia/Shanghai")
    private val meta = LedgerMeta(
        ledgerId = id,
        enabledAtUtc = Instant.parse("2026-03-01T00:15:00Z"),
        zoneId = zone,
        rulesVersion = 2,
        schemaVersion = 2,
        weekStart = WeekStart.MONDAY,
    )

    @Test
    fun `oldest complete cells come first and current day is only provisional`() = runBlocking {
        val store = InMemoryLedgerReadStore(meta)
        val now = Instant.parse("2026-03-01T03:05:00Z")
        val plan = CapturePlanner(meta, CapturePolicy(recentRecheckHours = 0, recentRecheckDays = 0)).plan(now, store)

        val completed = plan.candidates.filter { it.isClosed }
        assertEquals(
            listOf(
                "2026-03-01T01:00:00Z" to "2026-03-01T02:00:00Z",
                "2026-03-01T01:00:00Z" to "2026-03-01T02:00:00Z",
                "2026-03-01T02:00:00Z" to "2026-03-01T03:00:00Z",
                "2026-03-01T02:00:00Z" to "2026-03-01T03:00:00Z",
            ),
            completed.map { it.key.startUtc.toString() to it.key.endUtcExclusive.toString() },
        )
        assertEquals(Grain.HOUR, completed.first().key.grain)
        assertEquals(listOf(Transport.CELLULAR, Transport.WIFI), completed.take(2).map { it.key.transport })
        val current = plan.candidates.filter { it.reason == CandidateReason.PROVISIONAL_DAY }
        assertEquals(2, current.size)
        assertTrue(current.all { it.recordClass == RecordClass.PROVISIONAL })
        assertTrue(current.all { it.queryEndUtcExclusive == now })
        assertTrue(current.all { it.key.grain == Grain.DAY })
        assertTrue(current.all { !it.queryStartUtc.isBefore(meta.enabledAtUtc) })
    }

    @Test
    fun `accepted pointers are not captured again and bounded work is reported`() = runBlocking {
        val store = InMemoryLedgerReadStore(meta)
        val first = CellKey(id, Grain.HOUR, Instant.parse("2026-03-01T01:00:00Z"), Instant.parse("2026-03-01T02:00:00Z"), Transport.CELLULAR)
        store.putAccepted(revision(first, Instant.parse("2026-03-01T01:01:00Z")))
        val plan = CapturePlanner(
            meta,
            CapturePolicy(maxCellsPerRun = 2, recentRecheckHours = 0, recentRecheckDays = 0),
        ).plan(Instant.parse("2026-03-01T03:05:00Z"), store)

        assertFalse(plan.candidates.any { it.key.storageKey == first.storageKey })
        assertEquals(2, plan.candidates.count { it.isClosed })
        assertEquals(1, plan.omittedByBound)
        assertEquals(2, plan.candidates.count { !it.isClosed })
    }

    @Test
    fun `DST day enumerates actual 25 hours rather than wall clock assumptions`() = runBlocking {
        val dstZone = ZoneId.of("America/New_York")
        val date = LocalDate.of(2026, 11, 1)
        val (enabled, _) = dayWindow(date, dstZone)
        val dstMeta = meta.copy(enabledAtUtc = enabled, zoneId = dstZone)
        val store = InMemoryLedgerReadStore(dstMeta)
        val now = LocalDate.of(2026, 11, 2).atStartOfDay(dstZone).toInstant().plusSeconds(1)
        val plan = CapturePlanner(
            dstMeta,
            CapturePolicy(maxCellsPerRun = 100, includeCurrentProvisional = false, recentRecheckHours = 0, recentRecheckDays = 0),
        ).plan(now, store)

        val dstHours = plan.candidates.filter { it.key.grain == Grain.HOUR && it.ledgerDay == date && it.key.transport == Transport.CELLULAR }
        assertEquals(25, dstHours.size)
        assertEquals(25, dstHours.map { it.key.startUtc to it.key.endUtcExclusive }.distinct().size)
        assertEquals(hourWindows(date, dstZone).size, dstHours.size)
        assertTrue(plan.candidates.any { it.key.grain == Grain.DAY && it.ledgerDay == date })
    }

    @Test
    fun `permission gap recovery is planned only for a recoverable captured gap`() = runBlocking {
        val store = InMemoryLedgerReadStore(meta)
        val key = CellKey(id, Grain.HOUR, Instant.parse("2026-03-01T01:00:00Z"), Instant.parse("2026-03-01T02:00:00Z"), Transport.CELLULAR)
        store.putAccepted(revision(key, Instant.parse("2026-03-01T01:01:00Z")))
        store.addGap(
            dev.trafficlight.ledger.model.CoverageGap(
                gapId = dev.trafficlight.ledger.model.GapId("gap"),
                ledgerId = id,
                startUtc = key.startUtc,
                endUtcExclusive = key.endUtcExclusive,
                transport = Transport.CELLULAR,
                reason = "capture:permission_denied",
                mayBeRecoveredBySystem = true,
                observedAtUtc = Instant.parse("2026-03-01T01:02:00Z"),
            ),
        )
        val plan = CapturePlanner(
            meta,
            CapturePolicy(maxCellsPerRun = 20, recentRecheckHours = 0, recentRecheckDays = 0),
        ).plan(Instant.parse("2026-03-01T02:05:00Z"), store)
        val recovery = plan.candidates.single { it.key.storageKey == key.storageKey }
        assertEquals(CandidateReason.RECOVERY, recovery.reason)
    }

    @Test
    fun `first observed day becomes a closed partial candidate at the next local midnight`() = runBlocking {
        val store = InMemoryLedgerReadStore(meta)
        val firstDate = meta.enabledAtUtc.atZone(zone).toLocalDate()
        val (nominalStart, nominalEnd) = dayWindow(firstDate, zone)
        val now = nominalEnd.plusSeconds(1)
        val plan = CapturePlanner(
            meta,
            CapturePolicy(maxCellsPerRun = 100, includeCurrentProvisional = true, recentRecheckHours = 0, recentRecheckDays = 0),
        ).plan(now, store)

        val day = plan.candidates.filter { it.key.grain == Grain.DAY && it.ledgerDay == firstDate }
        assertEquals(2, day.size)
        assertTrue(day.all { it.reason == CandidateReason.PARTIAL_FIRST_DAY })
        assertTrue(day.all { it.key.startUtc == nominalStart && it.key.endUtcExclusive == nominalEnd })
        assertTrue(day.all { it.queryStartUtc == meta.enabledAtUtc && it.queryEndUtcExclusive == nominalEnd })
        assertTrue(plan.candidates.all { it.queryStartUtc >= meta.enabledAtUtc })
        val hours = plan.candidates.filter { it.key.grain == Grain.HOUR && it.ledgerDay == firstDate }
        assertTrue(hours.none { it.key.startUtc.isBefore(meta.enabledAtUtc) })
        val current = plan.candidates.filter { it.reason == CandidateReason.PROVISIONAL_DAY }
        assertEquals(2, current.size)
        assertTrue(current.all { it.key.startUtc == nominalEnd && it.queryStartUtc == nominalEnd })
    }

    @Test
    fun `enabled at exact midnight is a complete day while one millisecond later is partial`() = runBlocking {
        val firstDate = meta.enabledAtUtc.atZone(zone).toLocalDate()
        val (dayStart, dayEnd) = dayWindow(firstDate, zone)
        val midnightMeta = meta.copy(enabledAtUtc = dayStart)
        val midnightPlan = CapturePlanner(
            midnightMeta,
            CapturePolicy(maxCellsPerRun = 100, includeCurrentProvisional = false, recentRecheckHours = 0, recentRecheckDays = 0),
        ).plan(dayEnd.plusSeconds(1), InMemoryLedgerReadStore(midnightMeta))
        val fullDay = midnightPlan.candidates.filter { it.key.grain == Grain.DAY && it.ledgerDay == firstDate }
        assertTrue(fullDay.all { it.reason == CandidateReason.BACKFILL_DAY })
        assertTrue(fullDay.all { it.queryStartUtc == dayStart && it.queryEndUtcExclusive == dayEnd })

        val justAfterMeta = meta.copy(enabledAtUtc = dayStart.plusMillis(1))
        val justAfterPlan = CapturePlanner(
            justAfterMeta,
            CapturePolicy(maxCellsPerRun = 100, includeCurrentProvisional = false, recentRecheckHours = 0, recentRecheckDays = 0),
        ).plan(dayEnd.plusSeconds(1), InMemoryLedgerReadStore(justAfterMeta))
        val partial = justAfterPlan.candidates.filter { it.key.grain == Grain.DAY && it.ledgerDay == firstDate }
        assertTrue(partial.all { it.reason == CandidateReason.PARTIAL_FIRST_DAY })
        assertTrue(partial.all { it.queryStartUtc == dayStart.plusMillis(1) && it.queryEndUtcExclusive == dayEnd })
        assertTrue(partial.all { it.key.startUtc == dayStart })
    }

    @Test
    fun `partial first day uses exact 23 and 25 hour DST boundaries`() = runBlocking {
        val dstZone = ZoneId.of("America/New_York")
        listOf(LocalDate.of(2026, 3, 8) to 23L, LocalDate.of(2026, 11, 1) to 25L).forEach { (date, expectedHours) ->
            val (start, end) = dayWindow(date, dstZone)
            val enabled = start.plusSeconds(1)
            val dstMeta = meta.copy(enabledAtUtc = enabled, zoneId = dstZone)
            val plan = CapturePlanner(
                dstMeta,
                CapturePolicy(maxCellsPerRun = 100, includeCurrentProvisional = false, recentRecheckHours = 0, recentRecheckDays = 0),
            ).plan(end.plusSeconds(1), InMemoryLedgerReadStore(dstMeta))
            val day = plan.candidates.filter { it.key.grain == Grain.DAY && it.ledgerDay == date && it.key.transport == Transport.CELLULAR }.single()
            assertEquals(enabled, day.queryStartUtc)
            assertEquals(end, day.queryEndUtcExclusive)
            assertEquals(Duration.ofHours(expectedHours), Duration.between(start, end))
            assertEquals(CandidateReason.PARTIAL_FIRST_DAY, day.reason)
            assertEquals(expectedHours - 1, plan.candidates.count {
                it.key.grain == Grain.HOUR && it.ledgerDay == date && it.key.transport == Transport.CELLULAR &&
                    !it.key.startUtc.isBefore(enabled) && !it.key.endUtcExclusive.isAfter(end)
            }.toLong())
        }
    }

    @Test
    fun `enabled instant assigns the partial first day in the ledger zone rather than UTC`() = runBlocking {
        val localZone = ZoneId.of("America/Los_Angeles")
        val enabled = Instant.parse("2026-01-02T02:00:00Z")
        val localMeta = meta.copy(enabledAtUtc = enabled, zoneId = localZone)
        val firstDate = LocalDate.of(2026, 1, 1)
        val (_, end) = dayWindow(firstDate, localZone)
        val plan = CapturePlanner(
            localMeta,
            CapturePolicy(maxCellsPerRun = 100, includeCurrentProvisional = false, recentRecheckHours = 0, recentRecheckDays = 0),
        ).plan(Instant.parse("2026-01-02T08:00:01Z"), InMemoryLedgerReadStore(localMeta))
        val day = plan.candidates.filter { it.key.grain == Grain.DAY && it.ledgerDay == firstDate }.single { it.key.transport == Transport.CELLULAR }

        assertEquals(CandidateReason.PARTIAL_FIRST_DAY, day.reason)
        assertEquals(enabled, day.queryStartUtc)
        assertEquals(end, day.queryEndUtcExclusive)
        assertEquals(Instant.parse("2026-01-01T08:00:00Z"), day.key.startUtc)
    }

    @Test
    fun `accepted partial day suppresses duplicate capture and rechecks only its real window`() = runBlocking {
        val firstDate = meta.enabledAtUtc.atZone(zone).toLocalDate()
        val (_, nominalEnd) = dayWindow(firstDate, zone)
        val key = CellKey(id, Grain.DAY, meta.enabledAtUtc.atZone(zone).toLocalDate().atStartOfDay(zone).toInstant(), nominalEnd, Transport.CELLULAR)
        val partial = partialRevision(key, meta.enabledAtUtc)
        val store = InMemoryLedgerReadStore(meta)
        store.putAccepted(partial)
        val now = nominalEnd.plusSeconds(1)
        val plan = CapturePlanner(
            meta,
            CapturePolicy(maxCellsPerRun = 100, includeCurrentProvisional = false, recentRecheckHours = 0, recentRecheckDays = 2),
        ).plan(now, store)

        val cellularDay = plan.candidates.filter { it.key.grain == Grain.DAY && it.ledgerDay == firstDate && it.key.transport == Transport.CELLULAR }
        assertEquals(1, cellularDay.size)
        assertEquals(CandidateReason.RECHECK_DAY, cellularDay.single().reason)
        assertEquals(meta.enabledAtUtc, cellularDay.single().queryStartUtc)
        assertEquals(nominalEnd, cellularDay.single().queryEndUtcExclusive)
        assertFalse(cellularDay.any { it.reason == CandidateReason.PARTIAL_FIRST_DAY || it.reason == CandidateReason.BACKFILL_DAY })
    }

    private fun revision(key: CellKey, observed: Instant): CellRevision {
        val component = RawComponent(10_001, RawBytes(10, 20))
        val submission = CellSubmission(
            ledgerId = id,
            recordClass = RecordClass.ACCEPTED,
            key = key,
            ledgerDay = key.startUtc.atZone(zone).toLocalDate(),
            observedAtUtc = observed,
            trigger = Trigger.TEST,
            durationMs = 1,
            sourceStatus = SourceStatus.OK,
            coverageStatus = CoverageStatus.REPORTED,
            deviceBytes = RawBytes(10, 20),
            components = listOf(component),
            attributions = listOf(AttributionResolution.unmapped(component.rawUid)),
        )
        return submission.toRevision(RevisionId("rev-${key.storageKey.hashCode()}"), SubmissionId("sub-${key.storageKey.hashCode()}"))
    }

    private fun partialRevision(key: CellKey, coverageStart: Instant): CellRevision {
        val submission = CellSubmission(
            ledgerId = id,
            recordClass = RecordClass.ACCEPTED,
            key = key,
            ledgerDay = key.startUtc.atZone(zone).toLocalDate(),
            observedAtUtc = key.endUtcExclusive.plusSeconds(1),
            trigger = Trigger.WORKER,
            durationMs = 1,
            sourceStatus = SourceStatus.OK,
            coverageStatus = CoverageStatus.REPORTED,
            deviceBytes = RawBytes(10, 20),
            components = emptyList(),
            attributions = emptyList(),
            observedWindow = ObservedWindow.tracking(key, coverageStart),
        )
        return submission.toRevision(RevisionId("rev-partial"), SubmissionId("sub-partial"))
    }
}
