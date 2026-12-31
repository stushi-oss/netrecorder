package dev.trafficlight.ledger.data

import androidx.room3.Entity
import androidx.room3.ForeignKey
import androidx.room3.Index
import androidx.room3.PrimaryKey

@Entity(tableName = "ledger_meta")
data class LedgerMetaEntity(
    @PrimaryKey val ledgerId: String,
    val enabledAtUtc: Long,
    val zoneId: String,
    val rulesVersion: Int,
    val schemaVersion: Int,
    val weekStart: String,
)

@Entity(
    tableName = "ledger_submission",
    indices = [
        Index(value = ["ledgerId", "recordClass", "fingerprint"], unique = true),
        Index(value = ["revisionId"], unique = true),
    ],
)
data class SubmissionEntity(
    @PrimaryKey val submissionId: String,
    val ledgerId: String,
    val recordClass: String,
    val fingerprint: String,
    val observedAtUtc: Long,
    val trigger: String,
    val durationMs: Long,
    val sourceStatus: String,
    val coverageStatus: String,
    val errorSummary: String?,
    val revisionId: String? = null,
)

/** One observed batch. Repeated effective facts may have zero new revisions but still gain attempts. */
@Entity(
    tableName = "capture_attempt",
    foreignKeys = [
        ForeignKey(
            entity = SubmissionEntity::class,
            parentColumns = ["submissionId"],
            childColumns = ["submissionId"],
            onDelete = ForeignKey.SET_NULL,
        ),
    ],
    indices = [
        Index(value = ["ledgerId", "recordClass", "fingerprint"], name = "index_attempt_claim"),
        Index(value = ["ledgerId", "observedAtUtc"], name = "index_attempt_time"),
        Index(value = ["submissionId"], name = "index_attempt_submission"),
    ],
)
data class CaptureAttemptEntity(
    @PrimaryKey val attemptId: String,
    val ledgerId: String,
    val recordClass: String,
    val fingerprint: String,
    val observedAtUtc: Long,
    val trigger: String,
    val durationMs: Long,
    val sourceStatus: String,
    val coverageStatus: String,
    val errorSummary: String?,
    val submissionId: String?,
)

@Entity(
    tableName = "cell_revision",
    foreignKeys = [
        ForeignKey(
            entity = SubmissionEntity::class,
            parentColumns = ["submissionId"],
            childColumns = ["submissionId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["submissionId"], unique = true),
        Index(value = ["ledgerId", "grain", "startUtc", "endUtcExclusive", "transport"], name = "index_cell_revision_cell"),
        Index(value = ["ledgerId", "ledgerDayEpochDay", "grain", "transport"], name = "index_cell_revision_day"),
        Index(value = ["state"], name = "index_cell_revision_state"),
    ],
)
data class RevisionEntity(
    @PrimaryKey val revisionId: String,
    val submissionId: String,
    val ledgerId: String,
    val recordClass: String,
    val grain: String,
    val startUtc: Long,
    val endUtcExclusive: Long,
    val ledgerDayEpochDay: Long,
    val transport: String,
    val observedAtUtc: Long,
    val trigger: String,
    val durationMs: Long,
    val sourceStatus: String,
    val coverageStatus: String,
    val deviceTxBytes: Long?,
    val deviceRxBytes: Long?,
    val componentTxBytes: String?,
    val componentRxBytes: String?,
    val differenceTxBytes: String?,
    val differenceRxBytes: String?,
    val consistency: String,
    val errorSummary: String?,
    val state: String,
    val conflictReason: String?,
    /** Null only for rows migrated from schema 1; readers map those to a complete legacy natural cell. */
    val coverageStartUtc: Long?,
    val coverageEndUtcExclusive: Long?,
    val coverageSource: String?,
)

@Entity(
    tableName = "component_bytes",
    primaryKeys = ["revisionId", "componentOrdinal"],
    foreignKeys = [
        ForeignKey(
            entity = RevisionEntity::class,
            parentColumns = ["revisionId"],
            childColumns = ["revisionId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index(value = ["revisionId", "rawUid"], name = "index_component_revision_uid")],
)
data class ComponentEntity(
    val revisionId: String,
    val componentOrdinal: Int,
    val rawUid: Int,
    val txBytes: Long,
    val rxBytes: Long,
)

@Entity(
    tableName = "attribution",
    primaryKeys = ["revisionId", "rawUid"],
    foreignKeys = [
        ForeignKey(
            entity = RevisionEntity::class,
            parentColumns = ["revisionId"],
            childColumns = ["revisionId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index(value = ["subjectId"], name = "index_attribution_subject")],
)
data class AttributionEntity(
    val revisionId: String,
    val rawUid: Int,
    val kind: String,
    val status: String,
    val subjectId: String?,
    val detail: String?,
)

@Entity(
    tableName = "coverage_gap",
    foreignKeys = [
        ForeignKey(
            entity = SubmissionEntity::class,
            parentColumns = ["submissionId"],
            childColumns = ["submissionId"],
            onDelete = ForeignKey.SET_NULL,
        ),
    ],
    indices = [
        Index(value = ["ledgerId", "startUtc", "endUtcExclusive", "transport"], name = "index_gap_window"),
        Index(value = ["submissionId"], name = "index_gap_submission"),
    ],
)
data class CoverageGapEntity(
    @PrimaryKey val gapId: String,
    val ledgerId: String,
    val startUtc: Long,
    val endUtcExclusive: Long,
    val transport: String,
    val reason: String,
    val mayBeRecoveredBySystem: Boolean,
    val observedAtUtc: Long,
    val submissionId: String?,
)

@Entity(
    tableName = "app_identity",
    indices = [Index(value = ["stableKey", "kind"], unique = true)],
)
data class AppIdentityEntity(
    @PrimaryKey val subjectId: String,
    val kind: String,
    val androidUserId: Int?,
    val stableKey: String,
)

@Entity(
    tableName = "installation_epoch",
    foreignKeys = [
        ForeignKey(
            entity = AppIdentityEntity::class,
            parentColumns = ["subjectId"],
            childColumns = ["subjectId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["subjectId"], name = "index_epoch_subject"),
        Index(value = ["androidUserId", "rawUid", "validFromUtc", "validUntilUtcExclusive"], name = "index_epoch_uid"),
    ],
)
data class InstallationEpochEntity(
    @PrimaryKey val epochId: String,
    val subjectId: String,
    val androidUserId: Int,
    val rawUid: Int,
    val validFromUtc: Long,
    val validUntilUtcExclusive: Long?,
    val mappingRevision: Int,
)

@Entity(
    tableName = "presentation_snapshot",
    foreignKeys = [
        ForeignKey(
            entity = AppIdentityEntity::class,
            parentColumns = ["subjectId"],
            childColumns = ["subjectId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index(value = ["subjectId", "observedAtUtc"], name = "index_snapshot_subject_time")],
)
data class PresentationSnapshotEntity(
    @PrimaryKey val snapshotId: String,
    val subjectId: String,
    val observedAtUtc: Long,
    val label: String,
    val iconKey: String?,
)

@Entity(
    tableName = "canonical_cell",
    primaryKeys = ["ledgerId", "grain", "startUtc", "endUtcExclusive", "transport"],
    foreignKeys = [
        ForeignKey(
            entity = RevisionEntity::class,
            parentColumns = ["revisionId"],
            childColumns = ["revisionId"],
            onDelete = ForeignKey.RESTRICT,
        ),
    ],
    indices = [
        Index(value = ["revisionId"], unique = true),
        Index(value = ["ledgerId", "startUtc", "endUtcExclusive"], name = "index_canonical_window"),
        Index(value = ["ledgerId", "ledgerDayEpochDay", "transport"], name = "index_canonical_day"),
    ],
)
data class CanonicalCellEntity(
    val ledgerId: String,
    val grain: String,
    val startUtc: Long,
    val endUtcExclusive: Long,
    val transport: String,
    val revisionId: String,
    val ledgerDayEpochDay: Long,
    val sealedAtUtc: Long?,
)

@Entity(
    tableName = "provisional_cell",
    primaryKeys = ["ledgerId", "grain", "startUtc", "endUtcExclusive", "transport"],
    foreignKeys = [
        ForeignKey(
            entity = RevisionEntity::class,
            parentColumns = ["revisionId"],
            childColumns = ["revisionId"],
            onDelete = ForeignKey.RESTRICT,
        ),
    ],
    indices = [Index(value = ["revisionId"], unique = true)],
)
data class ProvisionalCellEntity(
    val ledgerId: String,
    val grain: String,
    val startUtc: Long,
    val endUtcExclusive: Long,
    val transport: String,
    val revisionId: String,
    val ledgerDayEpochDay: Long,
)
