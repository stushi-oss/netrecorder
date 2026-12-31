package dev.trafficlight.ledger.model

import java.time.Instant

interface LedgerWriteStore {
    suspend fun submit(submission: CellSubmission, policy: CommitPolicy = CommitPolicy()): CommitResult

    /** Marks one accepted canonical as immutable for automatic replacement. */
    suspend fun seal(
        ledgerId: LedgerId,
        grain: Grain,
        startUtc: Instant,
        endUtcExclusive: Instant,
        transport: Transport,
        sealedAtUtc: Instant,
    ): Boolean

    /** The only path by which a queued late/stale conflict can become canonical. */
    suspend fun resolveConflict(revisionId: RevisionId, decision: ConflictDecision): Boolean

    suspend fun recordIdentity(identity: AppIdentity)
    suspend fun recordEpoch(epoch: InstallationEpoch)
    suspend fun rotateEpoch(previousEpochId: EpochId, replacement: InstallationEpoch)
    suspend fun recordPresentation(snapshot: PresentationSnapshot)

    /**
     * Clears capture-produced, recoverable gaps fully covered by a new
     * successful observation. Ledgers that do not track recoverable gaps may
     * keep this no-op default.
     */
    suspend fun resolveRecoveredGaps(
        ledgerId: LedgerId,
        startUtc: Instant,
        endUtcExclusive: Instant,
        transport: Transport,
    ): Int = 0
}
