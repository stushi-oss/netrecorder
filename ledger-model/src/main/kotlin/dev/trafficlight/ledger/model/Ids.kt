package dev.trafficlight.ledger.model

@JvmInline
value class LedgerId(val value: String) {
    init { require(value.isNotBlank()) { "ledger id must not be blank" } }
}

@JvmInline
value class RevisionId(val value: String) {
    init { require(value.isNotBlank()) { "revision id must not be blank" } }
}

@JvmInline
value class SubmissionId(val value: String) {
    init { require(value.isNotBlank()) { "submission id must not be blank" } }
}

@JvmInline
value class SubjectId(val value: String) {
    init { require(value.isNotBlank()) { "subject id must not be blank" } }
}

@JvmInline
value class EpochId(val value: String) {
    init { require(value.isNotBlank()) { "epoch id must not be blank" } }
}

@JvmInline
value class SnapshotId(val value: String) {
    init { require(value.isNotBlank()) { "snapshot id must not be blank" } }
}

@JvmInline
value class GapId(val value: String) {
    init { require(value.isNotBlank()) { "gap id must not be blank" } }
}
