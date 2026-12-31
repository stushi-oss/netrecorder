package dev.trafficlight.ledger.model

import java.time.Instant
import java.time.temporal.ChronoUnit

/**
 * Produces a deterministic retention plan. Phase 1 does not schedule or delete
 * data; the Room adapter can execute these actions in Phase 2.
 */
object RetentionPlanner {
    fun plan(
        meta: LedgerMeta,
        acceptedCanonicals: List<CellRevision>,
        conflicts: List<CellRevision>,
        nowUtc: Instant,
        policy: RetentionPolicy = RetentionPolicy(),
    ): List<RetentionAction> {
        val cutoff = nowUtc.minus(policy.hourlyRetentionDays, ChronoUnit.DAYS)
        val actions = mutableListOf<RetentionAction>()
        val days = acceptedCanonicals.filter { revision ->
            revision.key.grain == Grain.DAY &&
                revision.state == RevisionState.ACCEPTED &&
                // Accepted partial DAY keeps its complete observation window,
                // while the first incomplete hour is intentionally absent.
                // Never use it to authorize deletion of an hourly body.
                !revision.observedWindow.isPartialFor(revision.key) &&
                !revision.key.endUtcExclusive.isAfter(cutoff) &&
                revision.sourceStatus == SourceStatus.OK &&
                revision.coverageStatus == CoverageStatus.REPORTED &&
                revision.consistency in setOf(Consistency.MATCHED, Consistency.DEVICE_GREATER)
        }.groupBy { it.ledgerDay }

        days.toSortedMap().forEach { (date, dayRevisions) ->
            dayRevisions.sortedBy { it.key.transport }.forEach { dayRevision ->
                val transport = dayRevision.key.transport
                val expected = hourWindows(date, meta.zoneId)
                val hours = acceptedCanonicals.filter { revision ->
                    revision.key.ledgerId == meta.ledgerId &&
                        revision.key.grain == Grain.HOUR &&
                        revision.ledgerDay == date &&
                        revision.key.transport == transport &&
                        revision.state == RevisionState.ACCEPTED &&
                        revision.sourceStatus == SourceStatus.OK &&
                        revision.coverageStatus == CoverageStatus.REPORTED &&
                        revision.consistency in setOf(Consistency.MATCHED, Consistency.DEVICE_GREATER)
                }.associateBy { it.key.startUtc to it.key.endUtcExclusive }
                if (expected.isNotEmpty() && expected.all { it in hours }) {
                    val ids = expected.map { hours.getValue(it).revisionId }
                    actions += RetentionAction.CompressHourly(meta.ledgerId, date, transport, ids)
                }
            }
        }

        val conflictCutoff = nowUtc.minus(policy.failedRevisionRetentionDays, ChronoUnit.DAYS)
        val expiredConflicts = conflicts.filter {
            it.state in setOf(RevisionState.CONFLICT, RevisionState.REJECTED) && it.observedAtUtc.isBefore(conflictCutoff)
        }.map { it.revisionId }.sortedBy { it.value }
        if (expiredConflicts.isNotEmpty()) actions += RetentionAction.ClearExpiredConflictBodies(expiredConflicts)
        return actions
    }
}
