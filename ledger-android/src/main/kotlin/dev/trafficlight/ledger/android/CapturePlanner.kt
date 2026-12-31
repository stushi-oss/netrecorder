package dev.trafficlight.ledger.android

import dev.trafficlight.ledger.model.CellKey
import dev.trafficlight.ledger.model.CellRevision
import dev.trafficlight.ledger.model.Consistency
import dev.trafficlight.ledger.model.CoverageStatus
import dev.trafficlight.ledger.model.Grain
import dev.trafficlight.ledger.model.LedgerMeta
import dev.trafficlight.ledger.model.LedgerReadStore
import dev.trafficlight.ledger.model.RecordClass
import dev.trafficlight.ledger.model.SourceStatus
import dev.trafficlight.ledger.model.Transport
import dev.trafficlight.ledger.model.dayWindow
import dev.trafficlight.ledger.model.hourWindows
import java.time.Duration
import java.time.Instant
import java.time.LocalDate

data class CapturePolicy(
    val periodicIntervalMinutes: Int = 360,
    val maxCellsPerRun: Int = 24,
    val maxAttemptsPerCell: Int = 2,
    val retryDelayMs: Long = 250L,
    val recentRecheckHours: Int = 6,
    val recentRecheckDays: Int = 2,
    val includeCurrentProvisional: Boolean = true,
    val backfillStartUtc: Instant? = null,
) {
    init {
        require(periodicIntervalMinutes in setOf(15, 120, 360)) { "periodic interval must be 15, 120, or 360 minutes" }
        require(maxCellsPerRun > 0) { "maxCellsPerRun must be positive" }
        require(maxAttemptsPerCell in 1..4) { "maxAttemptsPerCell must be between 1 and 4" }
        require(retryDelayMs >= 0L) { "retry delay must not be negative" }
        require(recentRecheckHours >= 0 && recentRecheckDays >= 0) { "recheck windows must not be negative" }
    }
}

enum class CandidateReason {
    BACKFILL_HOUR,
    BACKFILL_DAY,
    PARTIAL_FIRST_DAY,
    RECOVERY,
    RECHECK_HOUR,
    RECHECK_DAY,
    PROVISIONAL_DAY,
}

data class CaptureCandidate(
    val key: CellKey,
    val ledgerDay: LocalDate,
    val recordClass: RecordClass,
    val reason: CandidateReason,
    val queryStartUtc: Instant,
    val queryEndUtcExclusive: Instant,
) {
    val isClosed: Boolean get() = reason != CandidateReason.PROVISIONAL_DAY
}

data class CapturePlan(
    val candidates: List<CaptureCandidate>,
    val trackingStartUtc: Instant,
    val missingClosedCells: Int,
    val recoverableGaps: Int,
    val recentRechecks: Int,
    val omittedByBound: Int,
)

/**
 * Plans whole natural cells in the ledger's fixed zone. It never writes or
 * advances an incremental cursor: each run re-derives missing cells and
 * recent rechecks from durable accepted/provisional pointers and gaps.
 */
class CapturePlanner(
    private val meta: LedgerMeta,
    private val policy: CapturePolicy,
) {
    suspend fun plan(nowUtc: Instant, store: LedgerReadStore): CapturePlan {
        val floor = policy.backfillStartUtc?.let { if (it.isAfter(meta.enabledAtUtc)) it else meta.enabledAtUtc }
            ?: meta.enabledAtUtc
        val zone = meta.zoneId
        val firstDate = floor.atZone(zone).toLocalDate()
        val today = nowUtc.atZone(zone).toLocalDate()
        val loadStart = firstDate.atStartOfDay(zone).toInstant()
        val accepted = store.acceptedCells(meta.ledgerId, loadStart, nowUtc.plusMillis(1))
        val gaps = store.coverageGaps(meta.ledgerId, loadStart, nowUtc.plusMillis(1))
        val acceptedKeys = accepted.mapTo(hashSetOf()) { it.key.storageKey }

        val naturalClosed = mutableListOf<PlannedClosedCell>()
        var date = firstDate
        while (!date.isAfter(today)) {
            hourWindows(date, zone).forEach { (start, end) ->
                if (!start.isBefore(floor) && !end.isAfter(nowUtc)) {
                    naturalClosed += PlannedClosedCell(
                        key = CellKey(meta.ledgerId, Grain.HOUR, start, end, Transport.CELLULAR),
                        ledgerDay = date,
                        reason = CandidateReason.BACKFILL_HOUR,
                        queryStartUtc = start,
                        queryEndUtcExclusive = end,
                    )
                }
            }
            if (!date.isAfter(today.minusDays(1))) {
                val (start, end) = dayWindow(date, zone)
                if (end.isAfter(floor) && !end.isAfter(nowUtc)) {
                    val queryStart = if (start.isBefore(floor)) floor else start
                    naturalClosed += PlannedClosedCell(
                        key = CellKey(meta.ledgerId, Grain.DAY, start, end, Transport.CELLULAR),
                        ledgerDay = date,
                        reason = if (queryStart == start) CandidateReason.BACKFILL_DAY else CandidateReason.PARTIAL_FIRST_DAY,
                        queryStartUtc = queryStart,
                        queryEndUtcExclusive = end,
                    )
                }
            }
            date = date.plusDays(1)
        }
        // The template transport is filled in below: every natural cell is
        // queried independently for both transports.
        val missing = mutableListOf<CaptureCandidate>()
        naturalClosed.forEach { planned ->
            Transport.entries.forEach { transport ->
                val key = planned.key.copy(transport = transport)
                if (key.storageKey !in acceptedKeys) {
                    missing += CaptureCandidate(
                        key,
                        planned.ledgerDay,
                        RecordClass.ACCEPTED,
                        planned.reason,
                        planned.queryStartUtc,
                        planned.queryEndUtcExclusive,
                    )
                }
            }
        }
        missing.sortWith(compareBy<CaptureCandidate> { it.key.endUtcExclusive }.thenBy { it.key.startUtc }.thenBy { it.key.transport })

        val byWindow = naturalClosed.groupBy { Triple(it.queryStartUtc, it.queryEndUtcExclusive, it.ledgerDay) }
        val recovery = mutableListOf<CaptureCandidate>()
        gaps.filter { it.mayBeRecoveredBySystem && it.reason.startsWith(GAP_PREFIX) }.forEach { gap ->
            val planned = byWindow[Triple(gap.startUtc, gap.endUtcExclusive, gap.startUtc.atZone(zone).toLocalDate())]
                .orEmpty().firstOrNull()
            if (planned != null) {
                val key = planned.key.copy(transport = gap.transport)
                if (key.storageKey in acceptedKeys) {
                    recovery += CaptureCandidate(
                        key,
                        planned.ledgerDay,
                        RecordClass.ACCEPTED,
                        CandidateReason.RECOVERY,
                        planned.queryStartUtc,
                        planned.queryEndUtcExclusive,
                    )
                }
            }
        }
        val missingKeys = missing.mapTo(hashSetOf()) { it.key.storageKey }
        val recoveryUnique = recovery.distinctBy { it.key.storageKey }
            .filter { it.key.storageKey !in missingKeys }
            .sortedWith(compareBy<CaptureCandidate> { it.key.endUtcExclusive }.thenBy { it.key.transport })

        val recentHourCutoff = nowUtc.minus(Duration.ofHours(policy.recentRecheckHours.toLong()))
        val recentDayCutoff = nowUtc.minus(Duration.ofDays(policy.recentRecheckDays.toLong()))
        val recoveryKeys = recoveryUnique.mapTo(hashSetOf()) { it.key.storageKey }
        val rechecks = accepted.asSequence()
            .filter {
                it.state == dev.trafficlight.ledger.model.RevisionState.ACCEPTED &&
                    it.sourceStatus == SourceStatus.OK &&
                    it.coverageStatus == CoverageStatus.REPORTED &&
                    it.consistency in setOf(Consistency.MATCHED, Consistency.DEVICE_GREATER)
            }
            .filter {
                val key = it.key
                val closed = !key.endUtcExclusive.isAfter(nowUtc) && key.storageKey !in recoveryKeys
                val recent = when (key.grain) {
                    Grain.HOUR -> policy.recentRecheckHours > 0 && !key.endUtcExclusive.isBefore(recentHourCutoff)
                    Grain.DAY -> policy.recentRecheckDays > 0 && !key.endUtcExclusive.isBefore(recentDayCutoff)
                }
                closed && recent
            }
            .map {
                CaptureCandidate(
                    key = it.key,
                    ledgerDay = it.ledgerDay,
                    recordClass = RecordClass.ACCEPTED,
                    reason = if (it.key.grain == Grain.HOUR) CandidateReason.RECHECK_HOUR else CandidateReason.RECHECK_DAY,
                    queryStartUtc = it.observedWindow.coverageStartUtc,
                    queryEndUtcExclusive = it.observedWindow.coverageEndUtcExclusive,
                )
            }
            .distinctBy { it.key.storageKey }
            .sortedWith(compareByDescending<CaptureCandidate> { it.key.endUtcExclusive }.thenBy { it.key.transport })
            .toList()

        val orderedCompleted = missing + recoveryUnique + rechecks
        val selectedCompleted = orderedCompleted.take(policy.maxCellsPerRun)
        val current = if (policy.includeCurrentProvisional) {
            val (dayStart, dayEnd) = dayWindow(today, zone)
            val queryStart = if (dayStart.isBefore(floor)) floor else dayStart
            if (nowUtc.isAfter(queryStart) && nowUtc.isBefore(dayEnd)) {
                val key = CellKey(meta.ledgerId, Grain.DAY, dayStart, dayEnd, Transport.CELLULAR)
                listOf(
                    CaptureCandidate(
                        key = key.copy(transport = Transport.CELLULAR),
                        ledgerDay = today,
                        recordClass = RecordClass.PROVISIONAL,
                        reason = CandidateReason.PROVISIONAL_DAY,
                        queryStartUtc = queryStart,
                        queryEndUtcExclusive = nowUtc,
                    ),
                    CaptureCandidate(
                        key = key.copy(transport = Transport.WIFI),
                        ledgerDay = today,
                        recordClass = RecordClass.PROVISIONAL,
                        reason = CandidateReason.PROVISIONAL_DAY,
                        queryStartUtc = queryStart,
                        queryEndUtcExclusive = nowUtc,
                    ),
                )
            } else {
                emptyList()
            }
        } else {
            emptyList()
        }
        // A current pointer does not suppress one refresh: it must be updated
        // as the open cell advances. The full-day key is never canonical.
        return CapturePlan(
            candidates = selectedCompleted + current,
            trackingStartUtc = floor,
            missingClosedCells = missing.size,
            recoverableGaps = recoveryUnique.size,
            recentRechecks = rechecks.size,
            omittedByBound = (orderedCompleted.size - selectedCompleted.size).coerceAtLeast(0),
        )
    }

    companion object {
        const val GAP_PREFIX = "capture:"
    }

    private data class PlannedClosedCell(
        val key: CellKey,
        val ledgerDay: LocalDate,
        val reason: CandidateReason,
        val queryStartUtc: Instant,
        val queryEndUtcExclusive: Instant,
    )
}
