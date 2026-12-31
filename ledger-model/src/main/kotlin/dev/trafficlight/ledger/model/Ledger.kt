package dev.trafficlight.ledger.model

import java.math.BigInteger
import java.security.MessageDigest
import java.time.Instant
import java.time.LocalDate

enum class Grain { HOUR, DAY }
enum class RecordClass { ACCEPTED, PROVISIONAL }
enum class RevisionState { ACCEPTED, CONFLICT, REJECTED }
enum class ConflictDecision { ACCEPT, REJECT }
enum class ConflictReason { LATE_AFTER_SEAL, STALE_OBSERVATION, SAME_OBSERVATION_CHANGED }

/**
 * How the actual observed window was chosen for a nominal [CellKey]. Natural
 * cells cover the complete key. A tracking-start window begins at the ledger
 * floor and ends at a closed day boundary. An open-tracking window is the
 * current provisional capture ending at the refresh instant. Legacy natural
 * is read only for schema-v1 rows and is semantically a complete natural cell.
 */
enum class CoverageWindowSource { NATURAL_CELL, TRACKING_START, OPEN_TRACKING, LEGACY_NATURAL }

data class ObservedWindow(
    val coverageStartUtc: Instant,
    val coverageEndUtcExclusive: Instant,
    val source: CoverageWindowSource,
) {
    init {
        require(coverageStartUtc.isBefore(coverageEndUtcExclusive)) { "observed coverage must be non-empty" }
    }

    fun isPartialFor(key: CellKey): Boolean =
        coverageStartUtc != key.startUtc || coverageEndUtcExclusive != key.endUtcExclusive

    companion object {
        fun natural(key: CellKey) = ObservedWindow(key.startUtc, key.endUtcExclusive, CoverageWindowSource.NATURAL_CELL)

        fun tracking(key: CellKey, coverageStartUtc: Instant) = ObservedWindow(
            coverageStartUtc = coverageStartUtc,
            coverageEndUtcExclusive = key.endUtcExclusive,
            source = if (coverageStartUtc == key.startUtc) CoverageWindowSource.NATURAL_CELL else CoverageWindowSource.TRACKING_START,
        )

        fun open(key: CellKey, coverageStartUtc: Instant, coverageEndUtcExclusive: Instant) = ObservedWindow(
            coverageStartUtc = coverageStartUtc,
            coverageEndUtcExclusive = coverageEndUtcExclusive,
            source = CoverageWindowSource.OPEN_TRACKING,
        )
    }
}

private fun requireValidObservedWindow(key: CellKey, observed: ObservedWindow) {
    require(!observed.coverageStartUtc.isBefore(key.startUtc)) { "coverage starts before its nominal cell" }
    require(!observed.coverageEndUtcExclusive.isAfter(key.endUtcExclusive)) { "coverage ends after its nominal cell" }
    when (observed.source) {
        CoverageWindowSource.NATURAL_CELL,
        CoverageWindowSource.LEGACY_NATURAL,
        -> require(!observed.isPartialFor(key)) { "natural coverage must equal its nominal cell" }
        CoverageWindowSource.TRACKING_START -> {
            require(observed.coverageStartUtc.isAfter(key.startUtc)) { "tracking-start coverage needs a later start" }
            require(observed.coverageEndUtcExclusive == key.endUtcExclusive) { "closed tracking coverage must reach the nominal end" }
        }
        CoverageWindowSource.OPEN_TRACKING ->
            require(observed.coverageEndUtcExclusive.isBefore(key.endUtcExclusive)) { "open coverage must precede the nominal end" }
    }
}

enum class Trigger {
    FOREGROUND,
    WORKER,
    MANUAL,
    WIDGET,
    BOOT,
    PACKAGE_REPLACED,
    BACKFILL,
    TEST,
}

data class CellKey(
    val ledgerId: LedgerId,
    val grain: Grain,
    val startUtc: Instant,
    val endUtcExclusive: Instant,
    val transport: Transport,
) {
    init { require(startUtc.isBefore(endUtcExclusive)) { "cell must be half-open and non-empty" } }

    fun overlaps(startUtc: Instant, endUtcExclusive: Instant): Boolean =
        this.startUtc.isBefore(endUtcExclusive) && this.endUtcExclusive.isAfter(startUtc)

    val storageKey: String
        get() = listOf(ledgerId.value, transport.name, grain.name, startUtc.toEpochMilli(), endUtcExclusive.toEpochMilli())
            .joinToString("|")

    companion object {
        fun forDay(ledgerId: LedgerId, date: LocalDate, zone: java.time.ZoneId, transport: Transport): CellKey {
            val (start, end) = dayWindow(date, zone)
            return CellKey(ledgerId, Grain.DAY, start, end, transport)
        }
    }
}

data class CoverageGap(
    val gapId: GapId,
    val ledgerId: LedgerId,
    val startUtc: Instant,
    val endUtcExclusive: Instant,
    val transport: Transport,
    val reason: String,
    val mayBeRecoveredBySystem: Boolean,
    val observedAtUtc: Instant,
) {
    init {
        require(startUtc.isBefore(endUtcExclusive)) { "gap must be non-empty" }
        require(reason.isNotBlank()) { "gap reason must not be blank" }
    }

    fun overlaps(startUtc: Instant, endUtcExclusive: Instant): Boolean =
        this.startUtc.isBefore(endUtcExclusive) && this.endUtcExclusive.isAfter(startUtc)
}

data class CellRevision(
    val revisionId: RevisionId,
    val submissionId: SubmissionId,
    val key: CellKey,
    val ledgerDay: LocalDate,
    val recordClass: RecordClass,
    val observedAtUtc: Instant,
    val trigger: Trigger,
    val durationMs: Long,
    val sourceStatus: SourceStatus,
    val coverageStatus: CoverageStatus,
    val deviceBytes: RawBytes?,
    val components: List<RawComponent>?,
    val attributions: List<AttributionResolution>,
    val reconciliation: Reconciliation,
    val errorSummary: String?,
    val state: RevisionState,
    val observedWindow: ObservedWindow = ObservedWindow.natural(key),
) {
    init {
        require(observedAtUtc == Instant.ofEpochMilli(observedAtUtc.toEpochMilli())) {
            "Room stores observation instants at millisecond precision"
        }
        require(durationMs >= 0L) { "duration must be non-negative" }
        require(errorSummary == null || errorSummary.length <= 1024) { "error summary is too long" }
        requireValidObservedWindow(key, observedWindow)
        require(components == null || attributions.map { it.rawUid }.toSet() == components.map { it.rawUid }.toSet()) {
            "each observed raw UID needs one attribution resolution"
        }
        require(components == null || attributions.size == components.size) { "attributions must be unique per UID" }
    }

    val consistency: Consistency get() = reconciliation.consistency
    val isCanonicalCandidate: Boolean get() = state == RevisionState.ACCEPTED
    val componentTxBytes: BigInteger? get() = reconciliation.componentTotal?.txBytes
    val componentRxBytes: BigInteger? get() = reconciliation.componentTotal?.rxBytes
    val differenceTxBytes: BigInteger? get() = reconciliation.difference?.txBytes
    val differenceRxBytes: BigInteger? get() = reconciliation.difference?.rxBytes
}

data class CellSubmission(
    val ledgerId: LedgerId,
    val recordClass: RecordClass,
    val key: CellKey,
    val ledgerDay: LocalDate,
    val observedAtUtc: Instant,
    val trigger: Trigger,
    val durationMs: Long,
    val sourceStatus: SourceStatus,
    val coverageStatus: CoverageStatus,
    val deviceBytes: RawBytes?,
    val components: List<RawComponent>?,
    val attributions: List<AttributionResolution>,
    val errorSummary: String? = null,
    val gaps: List<CoverageGap> = emptyList(),
    val attemptId: String? = null,
    val observedWindow: ObservedWindow = ObservedWindow.natural(key),
) {
    init {
        require(key.ledgerId == ledgerId) { "key belongs to another ledger" }
        require(observedAtUtc == Instant.ofEpochMilli(observedAtUtc.toEpochMilli())) { "millisecond precision required" }
        require(durationMs >= 0L) { "duration must be non-negative" }
        require(errorSummary == null || errorSummary.length <= 1024) { "error summary is too long" }
        require(attemptId == null || (attemptId.isNotBlank() && attemptId.length <= 128)) { "invalid attempt id" }
        val hasEvidence = deviceBytes != null || components != null
        require(sourceStatus != SourceStatus.DENIED && sourceStatus != SourceStatus.ERROR || !hasEvidence) {
            "a denied or errored submission cannot carry monetary evidence"
        }
        require(coverageStatus != CoverageStatus.REPORTED || hasEvidence) {
            "reported coverage requires a system value, including an explicit zero"
        }
        require(components != null || attributions.isEmpty()) { "attributions require raw components" }
        require(components == null || attributions.map { it.rawUid }.toSet() == components.map { it.rawUid }.toSet()) {
            "each observed raw UID needs one attribution resolution"
        }
        require(components == null || attributions.size == components.size) { "attributions must be unique per UID" }
        require(gaps.all { it.ledgerId == ledgerId }) { "gap belongs to another ledger" }
        requireValidObservedWindow(key, observedWindow)
    }

    val hasMonetaryEvidence: Boolean get() = deviceBytes != null || components != null
    val reconciliation: Reconciliation get() = Reconciler.reconcile(deviceBytes, components)
    val fingerprint: String get() = Fingerprint.of(this)
    val attemptKey: String get() = Fingerprint.attempt(this)

    fun toRevision(revisionId: RevisionId, submissionId: SubmissionId, state: RevisionState = RevisionState.ACCEPTED) =
        CellRevision(
            revisionId = revisionId,
            submissionId = submissionId,
            key = key,
            ledgerDay = ledgerDay,
            recordClass = recordClass,
            observedAtUtc = observedAtUtc,
            trigger = trigger,
            durationMs = durationMs,
            sourceStatus = sourceStatus,
            coverageStatus = coverageStatus,
            deviceBytes = deviceBytes,
            components = components,
            attributions = attributions,
            reconciliation = reconciliation,
            errorSummary = errorSummary,
            state = state,
            observedWindow = observedWindow,
        )
}

/** Immutable SHA-256 identity for effective facts; observation timing is excluded. */
object Fingerprint {
    fun of(submission: CellSubmission): String {
        val canonical = buildString {
            append(submission.ledgerId.value).append('\u0000')
            append(submission.recordClass.name).append('\u0000')
            append(submission.key.storageKey).append('\u0000')
            // A full natural window is already implied by the nominal key.
            // Keeping its encoding unchanged preserves schema-v1 idempotency.
            if (submission.observedWindow.isPartialFor(submission.key)) {
                append(submission.observedWindow.coverageStartUtc).append(':')
                    .append(submission.observedWindow.coverageEndUtcExclusive).append(':')
                    .append(submission.observedWindow.source.name).append('\u0000')
            }
            append(submission.sourceStatus.name).append('\u0000')
            append(submission.coverageStatus.name).append('\u0000')
            append(submission.deviceBytes?.let { "${it.txBytes}:${it.rxBytes}" } ?: "-").append('\u0000')
            if (submission.components == null) {
                append('-').append('\u0000')
            } else {
                append(submission.components.size).append(':')
                submission.components.sortedWith(compareBy<RawComponent> { it.rawUid }.thenBy { it.bytes.txBytes }.thenBy { it.bytes.rxBytes })
                    .forEach { append(it.rawUid).append(':').append(it.bytes.txBytes).append(':').append(it.bytes.rxBytes).append(';') }
                append('\u0000')
            }
            val byUid = submission.attributions.sortedBy { it.rawUid }
            byUid.forEach { append(it.stableEncoding()).append(';') }
            append('\u0000').append(submission.errorSummary ?: "-")
            append('\u0000')
            submission.gaps.sortedWith(
                compareBy<CoverageGap> { it.startUtc }.thenBy { it.endUtcExclusive }.thenBy { it.transport }
                    .thenBy { it.reason }.thenBy { it.mayBeRecoveredBySystem },
            ).forEach { append(it.startUtc).append(':').append(it.endUtcExclusive).append(':').append(it.transport).append(':').append(it.reason).append(':').append(it.mayBeRecoveredBySystem).append(';') }
        }
        val digest = MessageDigest.getInstance("SHA-256").digest(canonical.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }

    /** Identity for one retained observation attempt; effective-fact identity is [of]. */
    fun attempt(submission: CellSubmission): String {
        if (submission.attemptId != null) return submission.attemptId
        val canonical = listOf(
            of(submission),
            submission.observedAtUtc.toEpochMilli().toString(),
            submission.trigger.name,
            submission.durationMs.toString(),
            submission.errorSummary ?: "-",
        ).joinToString("\u0000")
        val digest = MessageDigest.getInstance("SHA-256").digest(canonical.toByteArray(Charsets.UTF_8))
        return "attempt-" + digest.joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }
}

data class CommitPolicy(
    val requireExplicitLateResolution: Boolean = true,
)

sealed interface CommitResult {
    data class CanonicalInserted(val revisionId: RevisionId, val recordClass: RecordClass) : CommitResult
    data class CanonicalReplaced(val revisionId: RevisionId, val previousRevisionId: RevisionId) : CommitResult
    data class ProvisionalUpdated(val revisionId: RevisionId, val previousRevisionId: RevisionId?) : CommitResult
    data class Idempotent(val submissionId: SubmissionId, val revisionId: RevisionId?) : CommitResult
    data class ConflictQueued(val revisionId: RevisionId, val reason: ConflictReason) : CommitResult
    data class AttemptOnly(val submissionId: SubmissionId) : CommitResult
}

data class SealedCell(val ledgerId: LedgerId, val grain: Grain, val startUtc: Instant, val endUtcExclusive: Instant, val transport: Transport, val sealedAtUtc: Instant)

data class RetentionPolicy(
    val hourlyRetentionDays: Long = 90,
    val failedRevisionRetentionDays: Long = 7,
) {
    init {
        require(hourlyRetentionDays >= 0) { "hour retention must not be negative" }
        require(failedRevisionRetentionDays >= 0) { "failed retention must not be negative" }
    }
}

sealed interface RetentionAction {
    data class CompressHourly(val ledgerId: LedgerId, val ledgerDay: LocalDate, val transport: Transport, val hourRevisionIds: List<RevisionId>) : RetentionAction
    data class ClearExpiredConflictBodies(val revisionIds: List<RevisionId>) : RetentionAction
}
