package dev.trafficlight.ledger.android

import androidx.room3.withWriteTransaction
import dev.trafficlight.ledger.data.LedgerDatabase
import dev.trafficlight.ledger.data.RoomLedgerRepository
import dev.trafficlight.ledger.model.CellRevision
import dev.trafficlight.ledger.model.Consistency
import dev.trafficlight.ledger.model.CoverageStatus
import dev.trafficlight.ledger.model.Grain
import dev.trafficlight.ledger.model.LedgerMeta
import dev.trafficlight.ledger.model.RetentionAction
import dev.trafficlight.ledger.model.RetentionPlanner
import dev.trafficlight.ledger.model.RetentionPolicy
import dev.trafficlight.ledger.model.RevisionState
import dev.trafficlight.ledger.model.SourceStatus
import dev.trafficlight.ledger.model.Transport
import dev.trafficlight.ledger.model.hourWindows
import java.time.Instant
import java.time.temporal.ChronoUnit

data class RetentionExecutionReport(
    val actionsApplied: Int,
    val hourRevisionsDeleted: Int,
    val bodiesRedacted: Int,
    val alreadyRedacted: Int,
    val rejected: Boolean,
    val rejectionReason: String?,
)

/**
 * Executes only an explicitly supplied RetentionPlanner plan. Every action is
 * revalidated inside one Room write transaction before any mutation. There is
 * no production scheduler in this class and no implicit default cleanup.
 */
class RetentionExecutor(
    private val database: LedgerDatabase,
    private val meta: LedgerMeta,
) {
    suspend fun execute(
        plan: List<RetentionAction>,
        nowUtc: Instant,
        policy: RetentionPolicy,
    ): RetentionExecutionReport = database.withWriteTransaction {
        val dao = database.ledgerDao()
        val hourlyCutoff = nowUtc.minus(policy.hourlyRetentionDays, ChronoUnit.DAYS)
        val failedCutoff = nowUtc.minus(policy.failedRevisionRetentionDays, ChronoUnit.DAYS)
        val hoursToDelete = mutableListOf<String>()
        val bodiesToRedact = mutableListOf<String>()
        var alreadyRedacted = 0
        var rejected: String? = null

        for (action in plan) {
            if (rejected != null) break
            when (action) {
                is RetentionAction.CompressHourly -> {
                    val expected = hourWindows(action.ledgerDay, meta.zoneId)
                    val dayStart = expected.firstOrNull()?.first
                    val dayEnd = expected.firstOrNull()?.second?.let { firstEnd ->
                        var end = firstEnd
                        expected.forEach { end = it.second }
                        end
                    }
                    if (action.ledgerId != meta.ledgerId || dayStart == null || dayEnd == null || dayEnd.isAfter(hourlyCutoff)) {
                        rejected = "hour compression target is not an expired cell of this ledger"
                        break
                    }
                    val dayPointer = dao.canonical(
                        action.ledgerId.value, Grain.DAY.name, dayStart.toEpochMilli(), dayEnd.toEpochMilli(), action.transport.name,
                    )
                    val day = dayPointer?.let { dao.revision(it.revisionId) }
                    val coverageIsNatural = day != null &&
                        (day.coverageStartUtc == null || day.coverageStartUtc == dayStart.toEpochMilli()) &&
                        (day.coverageEndUtcExclusive == null || day.coverageEndUtcExclusive == dayEnd.toEpochMilli())
                    if (!complete(day, Grain.DAY, action.transport, action.ledgerDay, expected = false) ||
                        !coverageIsNatural
                    ) {
                        rejected = "hour compression lacks a complete accepted natural DAY canonical"
                        break
                    }
                    if (action.hourRevisionIds.size != expected.size) {
                        rejected = "hour compression ids do not match the ledger-zone day"
                        break
                    }
                    val ids = action.hourRevisionIds.map { it.value }.toSet()
                    if (ids.size != expected.size) {
                        rejected = "hour compression ids are not unique"
                        break
                    }
                    for ((start, end) in expected) {
                        val pointer = dao.canonical(
                            action.ledgerId.value, Grain.HOUR.name, start.toEpochMilli(), end.toEpochMilli(), action.transport.name,
                        )
                        val row = pointer?.let { dao.revision(it.revisionId) }
                        if (pointer == null || pointer.revisionId !in ids ||
                            !complete(row, Grain.HOUR, action.transport, action.ledgerDay, expected = true, exactStart = start.toEpochMilli(), exactEnd = end.toEpochMilli()) ||
                            dao.provisionalReferenceCount(pointer.revisionId) != 0
                        ) {
                            rejected = "an hourly revision is no longer complete accepted evidence"
                            break
                        }
                        hoursToDelete += pointer.revisionId
                    }
                }

                is RetentionAction.ClearExpiredConflictBodies -> {
                    for (id in action.revisionIds) {
                        val row = dao.revision(id.value)
                        if (row == null || row.state !in setOf(RevisionState.CONFLICT.name, RevisionState.REJECTED.name) ||
                            row.observedAtUtc >= failedCutoff.toEpochMilli() ||
                            dao.canonicalReferenceCount(row.revisionId) != 0 ||
                            dao.provisionalReferenceCount(row.revisionId) != 0
                        ) {
                            rejected = "conflict body is missing, still live, or not expired under the supplied policy"
                            break
                        }
                        if (row.deviceTxBytes == null && row.componentTxBytes == null) {
                            alreadyRedacted += 1
                        } else {
                            bodiesToRedact += row.revisionId
                        }
                    }
                }
            }
        }

        if (rejected != null) {
            return@withWriteTransaction RetentionExecutionReport(0, 0, 0, 0, true, rejected)
        }
        hoursToDelete.distinct().forEach { id ->
            dao.deleteCanonicalByRevision(id)
            dao.deleteRevision(id)
        }
        bodiesToRedact.distinct().forEach { id ->
            dao.redactRevisionBody(id, "expired non-canonical body cleared by explicit retention policy")
            dao.deleteComponentsByRevision(id)
            dao.deleteAttributionsByRevision(id)
        }
        RetentionExecutionReport(
            actionsApplied = plan.size,
            hourRevisionsDeleted = hoursToDelete.distinct().size,
            bodiesRedacted = bodiesToRedact.distinct().size,
            alreadyRedacted = alreadyRedacted,
            rejected = false,
            rejectionReason = null,
        )
    }

    private fun complete(
        row: dev.trafficlight.ledger.data.RevisionEntity?,
        grain: Grain,
        transport: Transport,
        day: java.time.LocalDate,
        expected: Boolean,
        exactStart: Long? = null,
        exactEnd: Long? = null,
    ): Boolean {
        if (row == null) return false
        if (row.ledgerId != meta.ledgerId.value || row.grain != grain.name || row.transport != transport.name ||
            row.state != RevisionState.ACCEPTED.name || row.sourceStatus != SourceStatus.OK.name ||
            row.coverageStatus != CoverageStatus.REPORTED.name || row.consistency !in setOf(Consistency.MATCHED.name, Consistency.DEVICE_GREATER.name) ||
            row.ledgerDayEpochDay != day.toEpochDay()
        ) return false
        if (expected && (row.startUtc != exactStart || row.endUtcExclusive != exactEnd)) return false
        return row.deviceTxBytes != null && row.deviceRxBytes != null && row.componentTxBytes != null
    }
}

class RetentionController(
    private val repository: RoomLedgerRepository,
    private val executor: RetentionExecutor,
    private val meta: LedgerMeta,
) {
    suspend fun plan(nowUtc: Instant, policy: RetentionPolicy): List<RetentionAction> {
        val accepted = repository.acceptedCells(meta.ledgerId, Instant.EPOCH, nowUtc.plusMillis(1))
        val conflicts = repository.conflictRevisions(meta.ledgerId)
        return RetentionPlanner.plan(meta, accepted, conflicts, nowUtc, policy)
    }

    /** Caller must pass an explicit plan; [execute] never replans implicitly. */
    suspend fun execute(
        plan: List<RetentionAction>,
        nowUtc: Instant,
        policy: RetentionPolicy,
    ): RetentionExecutionReport = executor.execute(plan, nowUtc, policy)
}
