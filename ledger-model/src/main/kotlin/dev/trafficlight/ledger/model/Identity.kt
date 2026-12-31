package dev.trafficlight.ledger.model

import java.time.Instant
import java.time.LocalDate

enum class IdentityKind { APPLICATION, HOTSPOT }

data class AppIdentity(
    val subjectId: SubjectId,
    val kind: IdentityKind,
    val androidUserId: Int?,
    val stableKey: String,
) {
    init {
        require(androidUserId == null || androidUserId >= 0) { "Android user id must not be negative" }
        require(stableKey.isNotBlank()) { "stable identity key must not be blank" }
        require(kind != IdentityKind.APPLICATION || androidUserId != null) { "an application identity requires an Android user" }
    }

    companion object {
        /** Package names alone collide across Android users, so both are part of the key. */
        fun application(subjectId: SubjectId, androidUserId: Int, packageName: String): AppIdentity {
            require(packageName.isNotBlank()) { "package name must not be blank" }
            return AppIdentity(subjectId, IdentityKind.APPLICATION, androidUserId, "$androidUserId:$packageName")
        }

        fun hotspot(subjectId: SubjectId): AppIdentity =
            AppIdentity(subjectId, IdentityKind.HOTSPOT, null, "special:hotspot")
    }
}

/** A time-bounded observation of which subject owned a raw UID. */
data class InstallationEpoch(
    val epochId: EpochId,
    val subjectId: SubjectId,
    val androidUserId: Int,
    val rawUid: Int,
    val validFromUtc: Instant,
    val validUntilUtcExclusive: Instant?,
    val mappingRevision: Int,
) {
    init {
        require(androidUserId >= 0) { "Android user id must not be negative" }
        require(rawUid >= 0) { "application epochs cannot claim a special negative UID" }
        require(mappingRevision > 0) { "mapping revision must be positive" }
        require(validUntilUtcExclusive == null || validUntilUtcExclusive.isAfter(validFromUtc)) { "empty epoch" }
    }

    fun contains(utc: Instant): Boolean = !utc.isBefore(validFromUtc) &&
        (validUntilUtcExclusive == null || utc.isBefore(validUntilUtcExclusive))
}

enum class AttributionKind { APP, HOTSPOT, OTHER_USER, UNATTRIBUTED, SYSTEM_OR_SPECIAL, UNRESOLVED }
enum class AttributionStatus { RESOLVED, CLASSIFIED_SPECIAL, UNMAPPED, SHARED_UID, AMBIGUOUS_MAPPING }

data class AttributionResolution(
    val rawUid: Int,
    val kind: AttributionKind,
    val status: AttributionStatus,
    val subjectId: SubjectId? = null,
    val detail: String? = null,
) {
    init {
        require(detail == null || detail.length <= 256) { "attribution detail is too long" }
        require((kind == AttributionKind.APP) == (subjectId != null)) { "only resolved applications carry a subject" }
        require(status != AttributionStatus.RESOLVED || kind == AttributionKind.APP) { "resolved status requires an application" }
        require(kind != AttributionKind.APP || status == AttributionStatus.RESOLVED) { "application kind requires resolved status" }
    }

    fun stableEncoding(): String =
        listOf(rawUid, kind.name, status.name, subjectId?.value ?: "-", detail ?: "-").joinToString(":")

    companion object {
        fun app(rawUid: Int, subjectId: SubjectId) =
            AttributionResolution(rawUid, AttributionKind.APP, AttributionStatus.RESOLVED, subjectId)

        fun hotspot(rawUid: Int) =
            AttributionResolution(rawUid, AttributionKind.HOTSPOT, AttributionStatus.CLASSIFIED_SPECIAL)

        fun otherUser(rawUid: Int, detail: String? = null) =
            AttributionResolution(rawUid, AttributionKind.OTHER_USER, AttributionStatus.CLASSIFIED_SPECIAL, detail = detail)

        fun system(rawUid: Int, detail: String? = null) =
            AttributionResolution(rawUid, AttributionKind.SYSTEM_OR_SPECIAL, AttributionStatus.CLASSIFIED_SPECIAL, detail = detail)

        fun unmapped(rawUid: Int) =
            AttributionResolution(rawUid, AttributionKind.UNATTRIBUTED, AttributionStatus.UNMAPPED)

        fun shared(rawUid: Int, detail: String? = null) =
            AttributionResolution(rawUid, AttributionKind.UNRESOLVED, AttributionStatus.SHARED_UID, detail = detail)

        fun ambiguous(rawUid: Int, detail: String? = null) =
            AttributionResolution(rawUid, AttributionKind.UNRESOLVED, AttributionStatus.AMBIGUOUS_MAPPING, detail = detail)
    }
}

object UidClassifier {
    const val UID_TETHERING = -5
    const val UID_REMOVED = -4
    const val UID_ALL = -1
    const val FIRST_APPLICATION_UID = 10_000

    fun classifyWithoutApplication(rawUid: Int): AttributionResolution = when {
        rawUid == UID_TETHERING -> AttributionResolution.hotspot(rawUid)
        rawUid == UID_REMOVED -> AttributionResolution.system(rawUid, "removed UID")
        rawUid == UID_ALL -> AttributionResolution.system(rawUid, "aggregate sentinel is not an application")
        rawUid < 0 -> AttributionResolution.system(rawUid, "negative special UID")
        rawUid < FIRST_APPLICATION_UID -> AttributionResolution.system(rawUid, "system or shared UID")
        else -> AttributionResolution.unmapped(rawUid)
    }
}

data class RawUidObservation(
    val rawUid: Int,
    val androidUserId: Int?,
    val visibleSubjects: List<SubjectId>,
    val sharedUid: Boolean = false,
)

object IdentityResolver {
    /**
     * Resolves against epochs valid at the observation instant. A later reuse
     * of the same raw UID cannot change which subject an older epoch names.
     */
    fun resolve(
        observation: RawUidObservation,
        identities: Map<SubjectId, AppIdentity>,
        epochs: List<InstallationEpoch>,
        observedAtUtc: Instant,
    ): AttributionResolution {
        val active = epochs.filter { epoch ->
            epoch.rawUid == observation.rawUid &&
                epoch.contains(observedAtUtc) &&
                (observation.androidUserId == null || epoch.androidUserId == observation.androidUserId) &&
                identities[epoch.subjectId]?.kind == IdentityKind.APPLICATION
        }.map { it.subjectId }.toSet().toList()
        if (active.size == 1) {
            val subject = active.single()
            val identity = identities.getValue(subject)
            if (observation.androidUserId != null && identity.androidUserId != observation.androidUserId) {
                return AttributionResolution.ambiguous(observation.rawUid, "Android user mapping mismatch")
            }
            return AttributionResolution.app(observation.rawUid, subject)
        }
        if (active.size > 1) {
            return AttributionResolution.ambiguous(observation.rawUid, "multiple active subjects")
        }
        if (observation.sharedUid || observation.visibleSubjects.distinct().size > 1) {
            return AttributionResolution.shared(observation.rawUid, "shared by multiple packages")
        }
        return UidClassifier.classifyWithoutApplication(observation.rawUid)
    }
}

data class PresentationSnapshot(
    val snapshotId: SnapshotId,
    val subjectId: SubjectId,
    val observedAtUtc: Instant,
    val label: String,
    val iconKey: String?,
) {
    init {
        require(observedAtUtc == Instant.ofEpochMilli(observedAtUtc.toEpochMilli())) { "millisecond precision required" }
        require(label.isNotBlank() && label.length <= 256) { "invalid presentation label" }
        require(iconKey == null || (iconKey.isNotBlank() && iconKey.length <= 256)) { "invalid immutable icon key" }
    }
}

data class PresentationSelection(
    val subjectId: SubjectId,
    val label: String?,
    val iconKey: String?,
    val capturedAtUtc: Instant?,
) {
    companion object {
        /** Chooses history as it was known at the query cutoff, never a later rename. */
        fun at(subjectId: SubjectId, snapshots: List<PresentationSnapshot>, cutoffUtc: Instant): PresentationSelection {
            val selected = snapshots.filter { it.subjectId == subjectId && !it.observedAtUtc.isAfter(cutoffUtc) }
                .maxWithOrNull(compareBy<PresentationSnapshot> { it.observedAtUtc }.thenBy { it.snapshotId.value })
            return PresentationSelection(subjectId, selected?.label, selected?.iconKey, selected?.observedAtUtc)
        }
    }
}
