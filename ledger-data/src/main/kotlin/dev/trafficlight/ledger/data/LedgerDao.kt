package dev.trafficlight.ledger.data

import androidx.room3.Dao
import androidx.room3.Insert
import androidx.room3.OnConflictStrategy
import androidx.room3.Query

@Dao
interface LedgerDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertMetaIfAbsent(meta: LedgerMetaEntity): Long

    @Query("SELECT * FROM ledger_meta WHERE ledgerId = :ledgerId")
    suspend fun meta(ledgerId: String): LedgerMetaEntity?

    @Query("SELECT * FROM ledger_meta ORDER BY ledgerId LIMIT 1")
    suspend fun firstMeta(): LedgerMetaEntity?

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertSubmission(row: SubmissionEntity)

    @Query(
        "SELECT * FROM ledger_submission WHERE ledgerId = :ledgerId AND recordClass = :recordClass " +
            "AND fingerprint = :fingerprint LIMIT 1",
    )
    suspend fun findSubmission(ledgerId: String, recordClass: String, fingerprint: String): SubmissionEntity?

    @Query("SELECT * FROM ledger_submission WHERE submissionId = :submissionId")
    suspend fun submission(submissionId: String): SubmissionEntity?

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAttempt(row: CaptureAttemptEntity): Long

    @Query("UPDATE ledger_submission SET revisionId = :revisionId WHERE submissionId = :submissionId")
    suspend fun attachRevision(submissionId: String, revisionId: String)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertRevision(row: RevisionEntity)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertComponents(rows: List<ComponentEntity>)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertAttributions(rows: List<AttributionEntity>)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertGaps(rows: List<CoverageGapEntity>)

    @Query(
        "DELETE FROM coverage_gap WHERE ledgerId = :ledgerId AND transport = :transport " +
            "AND mayBeRecoveredBySystem = 1 AND reason LIKE 'capture:%' " +
            "AND startUtc >= :startUtc AND endUtcExclusive <= :endUtcExclusive",
    )
    suspend fun deleteRecoveredGaps(
        ledgerId: String,
        startUtc: Long,
        endUtcExclusive: Long,
        transport: String,
    ): Int

    @Query("SELECT * FROM cell_revision WHERE revisionId = :revisionId")
    suspend fun revision(revisionId: String): RevisionEntity?

    @Query("SELECT * FROM component_bytes WHERE revisionId = :revisionId ORDER BY componentOrdinal")
    suspend fun components(revisionId: String): List<ComponentEntity>

    @Query("SELECT * FROM attribution WHERE revisionId = :revisionId ORDER BY rawUid")
    suspend fun attributions(revisionId: String): List<AttributionEntity>

    @Query(
        "SELECT * FROM canonical_cell WHERE ledgerId = :ledgerId AND grain = :grain " +
            "AND startUtc = :startUtc AND endUtcExclusive = :endUtcExclusive AND transport = :transport LIMIT 1",
    )
    suspend fun canonical(
        ledgerId: String,
        grain: String,
        startUtc: Long,
        endUtcExclusive: Long,
        transport: String,
    ): CanonicalCellEntity?

    @Query(
        "SELECT * FROM provisional_cell WHERE ledgerId = :ledgerId AND grain = :grain " +
            "AND startUtc = :startUtc AND endUtcExclusive = :endUtcExclusive AND transport = :transport LIMIT 1",
    )
    suspend fun provisional(
        ledgerId: String,
        grain: String,
        startUtc: Long,
        endUtcExclusive: Long,
        transport: String,
    ): ProvisionalCellEntity?

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertCanonical(row: CanonicalCellEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun replaceCanonical(row: CanonicalCellEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun replaceProvisional(row: ProvisionalCellEntity)

    @Query("DELETE FROM provisional_cell WHERE revisionId = :revisionId")
    suspend fun deleteProvisionalByRevision(revisionId: String)

    @Query(
        "DELETE FROM provisional_cell WHERE ledgerId = :ledgerId AND grain = :grain AND startUtc = :startUtc " +
            "AND endUtcExclusive = :endUtcExclusive AND transport = :transport",
    )
    suspend fun deleteProvisionalExact(
        ledgerId: String,
        grain: String,
        startUtc: Long,
        endUtcExclusive: Long,
        transport: String,
    )

    @Query(
        "DELETE FROM provisional_cell WHERE ledgerId = :ledgerId AND ledgerDayEpochDay = :epochDay " +
            "AND transport = :transport",
    )
    suspend fun deleteProvisionalForDay(ledgerId: String, epochDay: Long, transport: String)

    @Query(
        "UPDATE canonical_cell SET sealedAtUtc = :sealedAtUtc WHERE ledgerId = :ledgerId AND grain = :grain " +
            "AND startUtc = :startUtc AND endUtcExclusive = :endUtcExclusive AND transport = :transport",
    )
    suspend fun seal(
        ledgerId: String,
        grain: String,
        startUtc: Long,
        endUtcExclusive: Long,
        transport: String,
        sealedAtUtc: Long,
    ): Int

    @Query("UPDATE cell_revision SET state = :state WHERE revisionId = :revisionId")
    suspend fun setRevisionState(revisionId: String, state: String)

    @Query(
        "SELECT r.* FROM cell_revision AS r INNER JOIN canonical_cell AS c ON c.revisionId = r.revisionId " +
            "WHERE r.ledgerId = :ledgerId AND r.startUtc < :endUtcExclusive AND r.endUtcExclusive > :startUtc " +
            "AND r.state = 'ACCEPTED' ORDER BY r.startUtc, r.transport",
    )
    suspend fun acceptedCells(ledgerId: String, startUtc: Long, endUtcExclusive: Long): List<RevisionEntity>

    @Query("SELECT * FROM component_bytes WHERE revisionId IN (:revisionIds) ORDER BY revisionId, componentOrdinal")
    suspend fun componentsForRevisions(revisionIds: List<String>): List<ComponentEntity>

    @Query("SELECT * FROM attribution WHERE revisionId IN (:revisionIds) ORDER BY revisionId, rawUid")
    suspend fun attributionsForRevisions(revisionIds: List<String>): List<AttributionEntity>

    @Query(
        "SELECT r.* FROM cell_revision AS r INNER JOIN provisional_cell AS p ON p.revisionId = r.revisionId " +
            "WHERE r.ledgerId = :ledgerId AND r.startUtc < :endUtcExclusive AND r.endUtcExclusive > :startUtc " +
            "AND r.state = 'ACCEPTED' ORDER BY r.startUtc, r.transport",
    )
    suspend fun provisionalCells(ledgerId: String, startUtc: Long, endUtcExclusive: Long): List<RevisionEntity>

    @Query(
        "SELECT MIN(startUtc) FROM (" +
            "SELECT COALESCE(r.coverageStartUtc, r.startUtc) AS startUtc FROM cell_revision AS r INNER JOIN canonical_cell AS c ON c.revisionId = r.revisionId " +
            "WHERE r.ledgerId = :ledgerId AND r.state = 'ACCEPTED' UNION ALL " +
            "SELECT g.startUtc AS startUtc FROM coverage_gap AS g WHERE g.ledgerId = :ledgerId)",
    )
    suspend fun earliestEvidenceStart(ledgerId: String): Long?

    @Query(
        "SELECT * FROM coverage_gap WHERE ledgerId = :ledgerId AND startUtc < :endUtcExclusive " +
            "AND endUtcExclusive > :startUtc ORDER BY startUtc, transport",
    )
    suspend fun gaps(ledgerId: String, startUtc: Long, endUtcExclusive: Long): List<CoverageGapEntity>

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertIdentity(row: AppIdentityEntity)

    @Query("SELECT * FROM app_identity WHERE subjectId = :subjectId")
    suspend fun identity(subjectId: String): AppIdentityEntity?

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertEpoch(row: InstallationEpochEntity)

    @Query(
        "SELECT * FROM installation_epoch WHERE androidUserId = :androidUserId AND rawUid = :rawUid " +
            "AND validFromUtc < :untilUtc AND (validUntilUtcExclusive IS NULL OR validUntilUtcExclusive > :fromUtc)",
    )
    suspend fun overlappingEpochs(androidUserId: Int, rawUid: Int, fromUtc: Long, untilUtc: Long): List<InstallationEpochEntity>

    @Query("SELECT * FROM installation_epoch WHERE epochId = :epochId")
    suspend fun epoch(epochId: String): InstallationEpochEntity?

    @Query("UPDATE installation_epoch SET validUntilUtcExclusive = :validUntilUtc WHERE epochId = :epochId")
    suspend fun closeEpoch(epochId: String, validUntilUtc: Long)

    @Query(
        "SELECT * FROM installation_epoch WHERE rawUid = :rawUid AND validFromUtc <= :observedAtUtc " +
            "AND (validUntilUtcExclusive IS NULL OR validUntilUtcExclusive > :observedAtUtc) ORDER BY mappingRevision, epochId",
    )
    suspend fun epochsForUid(rawUid: Int, observedAtUtc: Long): List<InstallationEpochEntity>

    @Query(
        "SELECT * FROM installation_epoch WHERE rawUid = :rawUid AND validUntilUtcExclusive IS NULL " +
            "ORDER BY validFromUtc, epochId",
    )
    suspend fun activeEpochsForUid(rawUid: Int): List<InstallationEpochEntity>

    @Query("SELECT * FROM installation_epoch WHERE rawUid = :rawUid ORDER BY validFromUtc, epochId")
    suspend fun allEpochsForUid(rawUid: Int): List<InstallationEpochEntity>

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertSnapshot(row: PresentationSnapshotEntity)

    @Query("SELECT * FROM presentation_snapshot WHERE subjectId = :subjectId ORDER BY observedAtUtc, snapshotId")
    suspend fun snapshots(subjectId: String): List<PresentationSnapshotEntity>

    @Query(
        "SELECT * FROM cell_revision WHERE ledgerId = :ledgerId AND state IN ('CONFLICT', 'REJECTED') " +
            "ORDER BY observedAtUtc, revisionId",
    )
    suspend fun conflictRevisions(ledgerId: String): List<RevisionEntity>

    @Query("DELETE FROM canonical_cell WHERE revisionId = :revisionId")
    suspend fun deleteCanonicalByRevision(revisionId: String): Int

    @Query("SELECT COUNT(*) FROM canonical_cell WHERE revisionId = :revisionId")
    suspend fun canonicalReferenceCount(revisionId: String): Int

    @Query("SELECT COUNT(*) FROM provisional_cell WHERE revisionId = :revisionId")
    suspend fun provisionalReferenceCount(revisionId: String): Int

    @Query("DELETE FROM component_bytes WHERE revisionId = :revisionId")
    suspend fun deleteComponentsByRevision(revisionId: String): Int

    @Query("DELETE FROM attribution WHERE revisionId = :revisionId")
    suspend fun deleteAttributionsByRevision(revisionId: String): Int

    @Query("DELETE FROM cell_revision WHERE revisionId = :revisionId")
    suspend fun deleteRevision(revisionId: String): Int

    @Query(
        "UPDATE cell_revision SET deviceTxBytes = NULL, deviceRxBytes = NULL, componentTxBytes = NULL, " +
            "componentRxBytes = NULL, differenceTxBytes = NULL, differenceRxBytes = NULL, " +
            "consistency = 'NOT_ASSESSABLE', errorSummary = :summary WHERE revisionId = :revisionId",
    )
    suspend fun redactRevisionBody(revisionId: String, summary: String): Int

    @Query("SELECT COUNT(*) FROM provisional_cell")
    suspend fun provisionalCount(): Long

    @Query("SELECT COUNT(*) FROM coverage_gap")
    suspend fun gapCount(): Long

    @Query("SELECT COUNT(*) FROM cell_revision")
    suspend fun revisionCount(): Long

    @Query("SELECT COUNT(*) FROM ledger_submission")
    suspend fun submissionCount(): Long

    @Query("SELECT COUNT(*) FROM capture_attempt")
    suspend fun attemptCount(): Long

    @Query("SELECT COUNT(*) FROM component_bytes")
    suspend fun componentCount(): Long

    @Query("SELECT COUNT(*) FROM attribution")
    suspend fun attributionCount(): Long

    @Query("SELECT COUNT(*) FROM app_identity")
    suspend fun identityCount(): Long

    @Query("SELECT COUNT(*) FROM presentation_snapshot")
    suspend fun snapshotCount(): Long

    @Query("SELECT COUNT(*) FROM canonical_cell")
    suspend fun canonicalCount(): Long
}
