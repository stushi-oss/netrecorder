package dev.trafficlight.ledger.data

import androidx.room3.withWriteTransaction
import androidx.room3.withReadTransaction
import dev.trafficlight.ledger.model.AppIdentity
import dev.trafficlight.ledger.model.AttributionResolution
import dev.trafficlight.ledger.model.CellKey
import dev.trafficlight.ledger.model.CellRevision
import dev.trafficlight.ledger.model.CellSubmission
import dev.trafficlight.ledger.model.CommitPolicy
import dev.trafficlight.ledger.model.CommitResult
import dev.trafficlight.ledger.model.ConflictDecision
import dev.trafficlight.ledger.model.ConflictReason
import dev.trafficlight.ledger.model.CoverageGap
import dev.trafficlight.ledger.model.CoverageStatus
import dev.trafficlight.ledger.model.CoverageWindowSource
import dev.trafficlight.ledger.model.EpochId
import dev.trafficlight.ledger.model.GapId
import dev.trafficlight.ledger.model.Grain
import dev.trafficlight.ledger.model.IdentityKind
import dev.trafficlight.ledger.model.InstallationEpoch
import dev.trafficlight.ledger.model.LedgerId
import dev.trafficlight.ledger.model.LedgerMeta
import dev.trafficlight.ledger.model.LedgerReadStore
import dev.trafficlight.ledger.model.LedgerWriteStore
import dev.trafficlight.ledger.model.ObservedWindow
import dev.trafficlight.ledger.model.PresentationSnapshot
import dev.trafficlight.ledger.model.RecordClass
import dev.trafficlight.ledger.model.Reconciler
import dev.trafficlight.ledger.model.RevisionId
import dev.trafficlight.ledger.model.RevisionState
import dev.trafficlight.ledger.model.SnapshotId
import dev.trafficlight.ledger.model.SourceStatus
import dev.trafficlight.ledger.model.SubjectId
import dev.trafficlight.ledger.model.SubmissionId
import dev.trafficlight.ledger.model.Transport
import dev.trafficlight.ledger.model.Trigger
import dev.trafficlight.ledger.model.WeekStart
import java.math.BigInteger
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

class RoomLedgerRepository(private val database: LedgerDatabase) : LedgerReadStore, LedgerWriteStore {
    private val dao = database.ledgerDao()

    suspend fun initializeLedger(meta: LedgerMeta): Unit {
        require(meta.schemaVersion == LEDGER_SCHEMA_VERSION) {
            "this binary stores ledger schema $LEDGER_SCHEMA_VERSION"
        }
        database.withWriteTransaction transaction@{
            val existing = dao.firstMeta()
            if (existing != null) {
                require(existing.ledgerId == meta.ledgerId.value) { "database already belongs to another ledger" }
                return@transaction
            }
            dao.insertMetaIfAbsent(meta.toEntity())
            Unit
        }
    }

    override suspend fun ledgerMeta(ledgerId: LedgerId): LedgerMeta? =
        dao.meta(ledgerId.value)?.toDomain()

    override suspend fun earliestEvidenceStart(ledgerId: LedgerId): Instant? =
        dao.earliestEvidenceStart(ledgerId.value)?.let(Instant::ofEpochMilli)

    override suspend fun acceptedCells(ledgerId: LedgerId, startUtc: Instant, endUtcExclusive: Instant): List<CellRevision> =
        database.withReadTransaction transaction@{
            hydrate(dao.acceptedCells(ledgerId.value, startUtc.toEpochMilli(), endUtcExclusive.toEpochMilli()))
        }

    override suspend fun provisionalCells(ledgerId: LedgerId, startUtc: Instant, endUtcExclusive: Instant): List<CellRevision> =
        database.withReadTransaction transaction@{
            hydrate(dao.provisionalCells(ledgerId.value, startUtc.toEpochMilli(), endUtcExclusive.toEpochMilli()))
        }

    override suspend fun coverageGaps(ledgerId: LedgerId, startUtc: Instant, endUtcExclusive: Instant): List<CoverageGap> =
        dao.gaps(ledgerId.value, startUtc.toEpochMilli(), endUtcExclusive.toEpochMilli()).map { it.toDomain() }

    override suspend fun presentationSnapshots(subjectId: SubjectId): List<PresentationSnapshot> =
        dao.snapshots(subjectId.value).map { it.toDomain() }

    /** UI-facing identity lookup; the historical label still comes from presentation snapshots. */
    suspend fun appIdentity(subjectId: SubjectId): AppIdentity? =
        dao.identity(subjectId.value)?.let { row ->
            AppIdentity(
                subjectId = SubjectId(row.subjectId),
                kind = IdentityKind.valueOf(row.kind),
                androidUserId = row.androidUserId,
                stableKey = row.stableKey,
            )
        }

    override suspend fun resolveRecoveredGaps(
        ledgerId: LedgerId,
        startUtc: Instant,
        endUtcExclusive: Instant,
        transport: Transport,
    ): Int = database.withWriteTransaction {
        dao.deleteRecoveredGaps(
            ledgerId.value,
            startUtc.toEpochMilli(),
            endUtcExclusive.toEpochMilli(),
            transport.name,
        )
    }

    override suspend fun submit(submission: CellSubmission, policy: CommitPolicy): CommitResult =
        database.withWriteTransaction transaction@{
            val ledger = dao.meta(submission.ledgerId.value) ?: error("ledger does not exist")
            require(ledger.schemaVersion == LEDGER_SCHEMA_VERSION) { "ledger schema mismatch" }
            val scope = submission.recordClass.name
            dao.findSubmission(submission.ledgerId.value, scope, submission.fingerprint)?.let { existing ->
                dao.insertAttempt(submission.toAttemptEntity(existing.submissionId))
                return@transaction CommitResult.Idempotent(
                    submissionId = SubmissionId(existing.submissionId),
                    revisionId = existing.revisionId?.let(::RevisionId),
                )
            }

            val submissionId = SubmissionId("sub-${scope.first()}-${submission.fingerprint}")
            dao.insertSubmission(submission.toSubmissionEntity(submissionId))
            dao.insertAttempt(submission.toAttemptEntity(submissionId.value))
            insertGaps(submission.gaps, submissionId)
            if (!submission.hasMonetaryEvidence) {
                return@transaction CommitResult.AttemptOnly(submissionId)
            }

            val revisionId = RevisionId("rev-${scope.first()}-${submission.fingerprint}")
            val existingPointer: Pair<String, Long?>? = when (submission.recordClass) {
                RecordClass.ACCEPTED -> dao.canonical(
                    submission.ledgerId.value,
                    submission.key.grain.name,
                    submission.key.startUtc.toEpochMilli(),
                    submission.key.endUtcExclusive.toEpochMilli(),
                    submission.key.transport.name,
                )?.let { it.revisionId to it.sealedAtUtc }
                RecordClass.PROVISIONAL -> dao.provisional(
                    submission.ledgerId.value,
                    submission.key.grain.name,
                    submission.key.startUtc.toEpochMilli(),
                    submission.key.endUtcExclusive.toEpochMilli(),
                    submission.key.transport.name,
                )?.let { it.revisionId to null }
            }

            var conflictReason: ConflictReason? = null
            if (existingPointer != null) {
                val previous = dao.revision(existingPointer.first) ?: error("canonical revision is missing")
                conflictReason = when {
                    submission.observedAtUtc.toEpochMilli() < previous.observedAtUtc -> ConflictReason.STALE_OBSERVATION
                    submission.observedAtUtc.toEpochMilli() == previous.observedAtUtc -> ConflictReason.SAME_OBSERVATION_CHANGED
                    submission.recordClass == RecordClass.ACCEPTED && existingPointer.second != null && policy.requireExplicitLateResolution ->
                        ConflictReason.LATE_AFTER_SEAL
                    else -> null
                }
            }

            val state = if (conflictReason == null) RevisionState.ACCEPTED else RevisionState.CONFLICT
            val revision = submission.toRevision(revisionId, submissionId, state)
            dao.insertRevision(revision.toEntity(conflictReason))
            insertChildren(revision)
            dao.attachRevision(submissionId.value, revisionId.value)

            if (conflictReason != null) {
                return@transaction CommitResult.ConflictQueued(revisionId, conflictReason)
            }

            when (submission.recordClass) {
                RecordClass.PROVISIONAL -> {
                    dao.replaceProvisional(revision.toProvisionalPointer())
                    if (existingPointer == null) {
                        CommitResult.CanonicalInserted(revisionId, RecordClass.PROVISIONAL)
                    } else {
                        CommitResult.ProvisionalUpdated(revisionId, RevisionId(existingPointer.first))
                    }
                }
                RecordClass.ACCEPTED -> {
                    if (existingPointer == null) {
                        dao.insertCanonical(revision.toCanonicalPointer(sealedAtUtc = null))
                    } else {
                        dao.replaceCanonical(revision.toCanonicalPointer(sealedAtUtc = existingPointer.second))
                    }
                    if (submission.key.grain == Grain.DAY) {
                        dao.deleteProvisionalForDay(
                            submission.ledgerId.value,
                            submission.ledgerDay.toEpochDay(),
                            submission.key.transport.name,
                        )
                    } else {
                        dao.deleteProvisionalExact(
                            submission.ledgerId.value,
                            submission.key.grain.name,
                            submission.key.startUtc.toEpochMilli(),
                            submission.key.endUtcExclusive.toEpochMilli(),
                            submission.key.transport.name,
                        )
                    }
                    if (existingPointer == null) {
                        CommitResult.CanonicalInserted(revisionId, RecordClass.ACCEPTED)
                    } else {
                        CommitResult.CanonicalReplaced(revisionId, RevisionId(existingPointer.first))
                    }
                }
            }
        }

    override suspend fun seal(
        ledgerId: LedgerId,
        grain: Grain,
        startUtc: Instant,
        endUtcExclusive: Instant,
        transport: Transport,
        sealedAtUtc: Instant,
    ): Boolean = database.withWriteTransaction transaction@{
        dao.seal(
            ledgerId.value,
            grain.name,
            startUtc.toEpochMilli(),
            endUtcExclusive.toEpochMilli(),
            transport.name,
            sealedAtUtc.toEpochMilli(),
        ) == 1
    }

    override suspend fun resolveConflict(revisionId: RevisionId, decision: ConflictDecision): Boolean =
        database.withWriteTransaction transaction@{
            val row = dao.revision(revisionId.value) ?: return@transaction false
            if (row.state != RevisionState.CONFLICT.name || row.recordClass != RecordClass.ACCEPTED.name) return@transaction false
            if (decision == ConflictDecision.REJECT) {
                dao.setRevisionState(revisionId.value, RevisionState.REJECTED.name)
                return@transaction true
            }
            val current = dao.canonical(row.ledgerId, row.grain, row.startUtc, row.endUtcExclusive, row.transport)
            val pointer = CanonicalCellEntity(
                ledgerId = row.ledgerId,
                grain = row.grain,
                startUtc = row.startUtc,
                endUtcExclusive = row.endUtcExclusive,
                transport = row.transport,
                revisionId = row.revisionId,
                ledgerDayEpochDay = row.ledgerDayEpochDay,
                sealedAtUtc = current?.sealedAtUtc,
            )
            dao.replaceCanonical(pointer)
            dao.setRevisionState(revisionId.value, RevisionState.ACCEPTED.name)
            if (row.grain == Grain.DAY.name) {
                dao.deleteProvisionalForDay(row.ledgerId, row.ledgerDayEpochDay, row.transport)
            }
            true
        }

    override suspend fun recordIdentity(identity: AppIdentity) = database.withWriteTransaction transaction@{
        val entity = identity.toEntity()
        val existing = dao.identity(identity.subjectId.value)
        if (existing != null) {
            require(existing == entity) { "identity ids are immutable" }
            return@transaction
        }
        dao.insertIdentity(entity)
    }

    override suspend fun recordEpoch(epoch: InstallationEpoch) = database.withWriteTransaction transaction@{
        val entity = epoch.toEntity()
        val existing = dao.epoch(epoch.epochId.value)
        if (existing != null) {
            require(existing == entity) { "installation epochs are immutable" }
            return@transaction
        }
        val until = epoch.validUntilUtcExclusive?.toEpochMilli() ?: Long.MAX_VALUE
        require(dao.overlappingEpochs(epoch.androidUserId, epoch.rawUid, epoch.validFromUtc.toEpochMilli(), until).isEmpty()) {
            "overlapping installation epochs for one raw UID"
        }
        dao.insertEpoch(entity)
    }

    override suspend fun rotateEpoch(previousEpochId: EpochId, replacement: InstallationEpoch) = database.withWriteTransaction transaction@{
        val previous = dao.epoch(previousEpochId.value) ?: error("previous epoch does not exist")
        require(previous.validFromUtc < replacement.validFromUtc.toEpochMilli()) { "replacement must start after previous epoch" }
        val until = replacement.validUntilUtcExclusive?.toEpochMilli() ?: Long.MAX_VALUE
        val overlapping = dao.overlappingEpochs(
            replacement.androidUserId,
            replacement.rawUid,
            replacement.validFromUtc.toEpochMilli(),
            until,
        ).filter { it.epochId != previous.epochId }
        require(overlapping.isEmpty()) { "replacement overlaps another epoch" }
        dao.closeEpoch(previous.epochId, replacement.validFromUtc.toEpochMilli())
        dao.insertEpoch(replacement.toEntity())
    }

    override suspend fun recordPresentation(snapshot: PresentationSnapshot) = database.withWriteTransaction transaction@{
        val entity = snapshot.toEntity()
        val existing = dao.snapshots(snapshot.subjectId.value).firstOrNull { it.snapshotId == snapshot.snapshotId.value }
        if (existing != null) {
            require(existing == entity) { "presentation snapshots are immutable" }
            return@transaction
        }
        dao.insertSnapshot(entity)
    }

    suspend fun rowCounts(): LedgerRowCounts = LedgerRowCounts(
        submissions = dao.submissionCount(),
        attempts = dao.attemptCount(),
        revisions = dao.revisionCount(),
        components = dao.componentCount(),
        canonicalCells = dao.canonicalCount(),
        attributions = dao.attributionCount(),
        identities = dao.identityCount(),
        presentations = dao.snapshotCount(),
        provisionalCells = dao.provisionalCount(),
        gaps = dao.gapCount(),
    )

    /** All immutable conflict/rejected revisions, including those awaiting explicit resolution. */
    suspend fun conflictRevisions(ledgerId: LedgerId): List<CellRevision> = database.withReadTransaction {
        hydrate(dao.conflictRevisions(ledgerId.value))
    }

    /** Installation epochs still open for one raw UID. */
    suspend fun activeEpochsForUid(rawUid: Int): List<InstallationEpoch> =
        dao.activeEpochsForUid(rawUid).map { it.toDomain() }

    suspend fun epochsForUid(rawUid: Int): List<InstallationEpoch> =
        dao.allEpochsForUid(rawUid).map { it.toDomain() }

    private suspend fun hydrate(rows: List<RevisionEntity>): List<CellRevision> {
        if (rows.isEmpty()) return emptyList()
        // SQLite's variable limit is below 1000 on older Android releases.
        val components = rows.map { it.revisionId }.chunked(500).flatMap { dao.componentsForRevisions(it) }
        val attributions = rows.map { it.revisionId }.chunked(500).flatMap { dao.attributionsForRevisions(it) }
        val byRevisionComponents = components.groupBy { it.revisionId }
        val byRevisionAttributions = attributions.groupBy { it.revisionId }
        return rows.map { row ->
            row.toDomain(byRevisionComponents[row.revisionId].orEmpty(), byRevisionAttributions[row.revisionId].orEmpty())
        }
    }

    private suspend fun insertChildren(revision: CellRevision) {
        val components = revision.components
        if (components != null) {
            dao.insertComponents(
                components.mapIndexed { index, component ->
                    ComponentEntity(
                        revisionId = revision.revisionId.value,
                        componentOrdinal = index,
                        rawUid = component.rawUid,
                        txBytes = component.bytes.txBytes,
                        rxBytes = component.bytes.rxBytes,
                    )
                },
            )
        }
        dao.insertAttributions(
            revision.attributions.map { attribution ->
                AttributionEntity(
                    revisionId = revision.revisionId.value,
                    rawUid = attribution.rawUid,
                    kind = attribution.kind.name,
                    status = attribution.status.name,
                    subjectId = attribution.subjectId?.value,
                    detail = attribution.detail,
                )
            },
        )
    }

    private suspend fun insertGaps(gaps: List<CoverageGap>, submissionId: SubmissionId) {
        if (gaps.isEmpty()) return
        dao.insertGaps(
            gaps.map { gap ->
                CoverageGapEntity(
                    gapId = gap.gapId.value,
                    ledgerId = gap.ledgerId.value,
                    startUtc = gap.startUtc.toEpochMilli(),
                    endUtcExclusive = gap.endUtcExclusive.toEpochMilli(),
                    transport = gap.transport.name,
                    reason = gap.reason,
                    mayBeRecoveredBySystem = gap.mayBeRecoveredBySystem,
                    observedAtUtc = gap.observedAtUtc.toEpochMilli(),
                    submissionId = submissionId.value,
                )
            },
        )
    }

    companion object {
        const val LEDGER_SCHEMA_VERSION = 2
        const val LEDGER_RULES_VERSION = 2
    }
}

data class LedgerRowCounts(
    val submissions: Long,
    val revisions: Long,
    val components: Long,
    val canonicalCells: Long,
    val attributions: Long = 0,
    val identities: Long = 0,
    val presentations: Long = 0,
    val attempts: Long = 0,
    val provisionalCells: Long = 0,
    val gaps: Long = 0,
)

internal fun createTestLedger(): LedgerMeta = LedgerMeta(
    ledgerId = LedgerId("test-ledger"),
    enabledAtUtc = Instant.parse("2026-01-01T00:00:00Z"),
    zoneId = ZoneId.of("UTC"),
    rulesVersion = RoomLedgerRepository.LEDGER_RULES_VERSION,
    schemaVersion = RoomLedgerRepository.LEDGER_SCHEMA_VERSION,
    weekStart = WeekStart.MONDAY,
)

private fun LedgerMeta.toEntity() = LedgerMetaEntity(
    ledgerId = ledgerId.value,
    enabledAtUtc = enabledAtUtc.toEpochMilli(),
    zoneId = zoneId.id,
    rulesVersion = rulesVersion,
    schemaVersion = schemaVersion,
    weekStart = weekStart.name,
)

private fun LedgerMetaEntity.toDomain(): LedgerMeta = LedgerMeta(
    ledgerId = LedgerId(ledgerId),
    enabledAtUtc = Instant.ofEpochMilli(enabledAtUtc),
    zoneId = ZoneId.of(zoneId),
    rulesVersion = rulesVersion,
    schemaVersion = schemaVersion,
    weekStart = WeekStart.valueOf(weekStart),
)

private fun CellSubmission.toSubmissionEntity(id: SubmissionId) = SubmissionEntity(
    submissionId = id.value,
    ledgerId = ledgerId.value,
    recordClass = recordClass.name,
    fingerprint = fingerprint,
    observedAtUtc = observedAtUtc.toEpochMilli(),
    trigger = trigger.name,
    durationMs = durationMs,
    sourceStatus = sourceStatus.name,
    coverageStatus = coverageStatus.name,
    errorSummary = errorSummary,
)

private fun CellSubmission.toAttemptEntity(submissionId: String) = CaptureAttemptEntity(
    attemptId = attemptKey,
    ledgerId = ledgerId.value,
    recordClass = recordClass.name,
    fingerprint = fingerprint,
    observedAtUtc = observedAtUtc.toEpochMilli(),
    trigger = trigger.name,
    durationMs = durationMs,
    sourceStatus = sourceStatus.name,
    coverageStatus = coverageStatus.name,
    errorSummary = errorSummary,
    submissionId = submissionId,
)

private fun CellRevision.toEntity(reason: ConflictReason?) = RevisionEntity(
    revisionId = revisionId.value,
    submissionId = submissionId.value,
    ledgerId = key.ledgerId.value,
    recordClass = recordClass.name,
    grain = key.grain.name,
    startUtc = key.startUtc.toEpochMilli(),
    endUtcExclusive = key.endUtcExclusive.toEpochMilli(),
    ledgerDayEpochDay = ledgerDay.toEpochDay(),
    transport = key.transport.name,
    observedAtUtc = observedAtUtc.toEpochMilli(),
    trigger = trigger.name,
    durationMs = durationMs,
    sourceStatus = sourceStatus.name,
    coverageStatus = coverageStatus.name,
    deviceTxBytes = deviceBytes?.txBytes,
    deviceRxBytes = deviceBytes?.rxBytes,
    componentTxBytes = reconciliation.componentTotal?.txBytes?.toString(),
    componentRxBytes = reconciliation.componentTotal?.rxBytes?.toString(),
    differenceTxBytes = reconciliation.difference?.txBytes?.toString(),
    differenceRxBytes = reconciliation.difference?.rxBytes?.toString(),
    consistency = reconciliation.consistency.name,
    errorSummary = errorSummary,
    state = state.name,
    conflictReason = reason?.name,
    coverageStartUtc = observedWindow.coverageStartUtc.toEpochMilli(),
    coverageEndUtcExclusive = observedWindow.coverageEndUtcExclusive.toEpochMilli(),
    coverageSource = observedWindow.source.name,
)

private fun CellRevision.toCanonicalPointer(sealedAtUtc: Long?) = CanonicalCellEntity(
    ledgerId = key.ledgerId.value,
    grain = key.grain.name,
    startUtc = key.startUtc.toEpochMilli(),
    endUtcExclusive = key.endUtcExclusive.toEpochMilli(),
    transport = key.transport.name,
    revisionId = revisionId.value,
    ledgerDayEpochDay = ledgerDay.toEpochDay(),
    sealedAtUtc = sealedAtUtc,
)

private fun CellRevision.toProvisionalPointer() = ProvisionalCellEntity(
    ledgerId = key.ledgerId.value,
    grain = key.grain.name,
    startUtc = key.startUtc.toEpochMilli(),
    endUtcExclusive = key.endUtcExclusive.toEpochMilli(),
    transport = key.transport.name,
    revisionId = revisionId.value,
    ledgerDayEpochDay = ledgerDay.toEpochDay(),
)

private fun RevisionEntity.toDomain(componentRows: List<ComponentEntity>, attributionRows: List<AttributionEntity>): CellRevision {
    val key = CellKey(
        ledgerId = LedgerId(ledgerId),
        grain = Grain.valueOf(grain),
        startUtc = Instant.ofEpochMilli(startUtc),
        endUtcExclusive = Instant.ofEpochMilli(endUtcExclusive),
        transport = Transport.valueOf(transport),
    )
    val components = if (componentTxBytes == null) null else componentRows.map {
        dev.trafficlight.ledger.model.RawComponent(it.rawUid, dev.trafficlight.ledger.model.RawBytes(it.txBytes, it.rxBytes))
    }
    val device = if (deviceTxBytes == null) null else dev.trafficlight.ledger.model.RawBytes(deviceTxBytes, deviceRxBytes!!)
    val attributions = attributionRows.map {
        AttributionResolution(
            rawUid = it.rawUid,
            kind = dev.trafficlight.ledger.model.AttributionKind.valueOf(it.kind),
            status = dev.trafficlight.ledger.model.AttributionStatus.valueOf(it.status),
            subjectId = it.subjectId?.let(::SubjectId),
            detail = it.detail,
        )
    }
    val reconciliation = Reconciler.reconcile(device, components)
    return CellRevision(
        revisionId = RevisionId(revisionId),
        submissionId = SubmissionId(submissionId),
        key = key,
        ledgerDay = LocalDate.ofEpochDay(ledgerDayEpochDay),
        recordClass = RecordClass.valueOf(recordClass),
        observedAtUtc = Instant.ofEpochMilli(observedAtUtc),
        trigger = Trigger.valueOf(trigger),
        durationMs = durationMs,
        sourceStatus = SourceStatus.valueOf(sourceStatus),
        coverageStatus = CoverageStatus.valueOf(coverageStatus),
        deviceBytes = device,
        components = components,
        attributions = attributions,
        reconciliation = reconciliation,
        errorSummary = errorSummary,
        state = RevisionState.valueOf(state),
        observedWindow = if (coverageStartUtc == null || coverageEndUtcExclusive == null || coverageSource == null) {
            ObservedWindow(key.startUtc, key.endUtcExclusive, CoverageWindowSource.LEGACY_NATURAL)
        } else {
            ObservedWindow(
                coverageStartUtc = Instant.ofEpochMilli(coverageStartUtc),
                coverageEndUtcExclusive = Instant.ofEpochMilli(coverageEndUtcExclusive),
                source = CoverageWindowSource.valueOf(coverageSource),
            )
        },
    )
}

private fun CoverageGapEntity.toDomain() = CoverageGap(
    gapId = GapId(gapId),
    ledgerId = LedgerId(ledgerId),
    startUtc = Instant.ofEpochMilli(startUtc),
    endUtcExclusive = Instant.ofEpochMilli(endUtcExclusive),
    transport = Transport.valueOf(transport),
    reason = reason,
    mayBeRecoveredBySystem = mayBeRecoveredBySystem,
    observedAtUtc = Instant.ofEpochMilli(observedAtUtc),
)

private fun InstallationEpochEntity.toDomain() = InstallationEpoch(
    epochId = EpochId(epochId),
    subjectId = SubjectId(subjectId),
    androidUserId = androidUserId,
    rawUid = rawUid,
    validFromUtc = Instant.ofEpochMilli(validFromUtc),
    validUntilUtcExclusive = validUntilUtcExclusive?.let(Instant::ofEpochMilli),
    mappingRevision = mappingRevision,
)

private fun AppIdentity.toEntity() = AppIdentityEntity(
    subjectId = subjectId.value,
    kind = kind.name,
    androidUserId = androidUserId,
    stableKey = stableKey,
)

private fun InstallationEpoch.toEntity() = InstallationEpochEntity(
    epochId = epochId.value,
    subjectId = subjectId.value,
    androidUserId = androidUserId,
    rawUid = rawUid,
    validFromUtc = validFromUtc.toEpochMilli(),
    validUntilUtcExclusive = validUntilUtcExclusive?.toEpochMilli(),
    mappingRevision = mappingRevision,
)

private fun PresentationSnapshot.toEntity() = PresentationSnapshotEntity(
    snapshotId = snapshotId.value,
    subjectId = subjectId.value,
    observedAtUtc = observedAtUtc.toEpochMilli(),
    label = label,
    iconKey = iconKey,
)

private fun PresentationSnapshotEntity.toDomain() = PresentationSnapshot(
    snapshotId = SnapshotId(snapshotId),
    subjectId = SubjectId(subjectId),
    observedAtUtc = Instant.ofEpochMilli(observedAtUtc),
    label = label,
    iconKey = iconKey,
)
