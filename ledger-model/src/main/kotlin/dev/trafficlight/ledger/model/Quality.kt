package dev.trafficlight.ledger.model

import java.math.BigInteger
import java.time.Instant

data class RawBytes(val txBytes: Long, val rxBytes: Long) {
    init {
        require(txBytes >= 0L) { "raw tx bytes must be non-negative" }
        require(rxBytes >= 0L) { "raw rx bytes must be non-negative" }
    }

    val totalBytes: BigInteger
        get() = BigInteger.valueOf(txBytes).add(BigInteger.valueOf(rxBytes))

    companion object {
        val ZERO = RawBytes(0L, 0L)
    }
}

/** Arbitrary precision is required for sums and signed differences. */
data class BigBytes(val txBytes: BigInteger, val rxBytes: BigInteger) {
    val totalBytes: BigInteger get() = txBytes.add(rxBytes)
    val isNonNegative: Boolean get() = txBytes.signum() >= 0 && rxBytes.signum() >= 0

    operator fun plus(other: BigBytes) = BigBytes(txBytes + other.txBytes, rxBytes + other.rxBytes)
    operator fun minus(other: BigBytes) = BigBytes(txBytes - other.txBytes, rxBytes - other.rxBytes)

    companion object {
        val ZERO = BigBytes(BigInteger.ZERO, BigInteger.ZERO)
        fun of(raw: RawBytes) = BigBytes(BigInteger.valueOf(raw.txBytes), BigInteger.valueOf(raw.rxBytes))
    }
}

enum class SourceStatus { OK, DENIED, ERROR, PARTIAL, UNKNOWN }
enum class CoverageStatus { REPORTED, KNOWN_UNCOVERED, UNKNOWN }
enum class Consistency { MATCHED, DEVICE_GREATER, UID_GREATER_CONFLICT, NOT_ASSESSABLE }

enum class Transport { CELLULAR, WIFI }

data class RawComponent(val rawUid: Int, val bytes: RawBytes)

data class Reconciliation(
    val devicePresent: Boolean,
    val componentPresent: Boolean,
    val deviceTotal: BigBytes?,
    val componentTotal: BigBytes?,
    val difference: BigBytes?,
    val consistency: Consistency,
)

/**
 * Reconciles device tx/rx against the raw UID rows from the same observation.
 * A successful query can explicitly report an empty list and therefore zero.
 * A null side means that no evidence was returned: it never becomes zero.
 */
object Reconciler {
    fun reconcile(device: RawBytes?, components: List<RawComponent>?): Reconciliation {
        val deviceTotal = device?.let(BigBytes::of)
        val componentTotal = components?.fold(BigBytes.ZERO) { sum, component ->
            sum + BigBytes.of(component.bytes)
        }
        val difference = if (deviceTotal != null && componentTotal != null) {
            deviceTotal - componentTotal
        } else {
            null
        }
        val status = when {
            difference == null -> Consistency.NOT_ASSESSABLE
            !difference.isNonNegative -> Consistency.UID_GREATER_CONFLICT
            difference == BigBytes.ZERO -> Consistency.MATCHED
            else -> Consistency.DEVICE_GREATER
        }
        return Reconciliation(
            devicePresent = device != null,
            componentPresent = components != null,
            deviceTotal = deviceTotal,
            componentTotal = componentTotal,
            difference = difference,
            consistency = status,
        )
    }
}

/** A canonical revision's nominal cell and the interval actually observed inside it. */
data class ObservedCoverage(
    val nominalStartUtc: Instant,
    val nominalEndUtcExclusive: Instant,
    val coverageStartUtc: Instant,
    val coverageEndUtcExclusive: Instant,
    val source: CoverageWindowSource,
) {
    val isPartial: Boolean
        get() = coverageStartUtc != nominalStartUtc || coverageEndUtcExclusive != nominalEndUtcExclusive
}

data class CoverageSummary(val windows: List<ObservedCoverage>) {
    val isPartial: Boolean get() = windows.any { it.isPartial }
    val partialWindows: List<ObservedCoverage> get() = windows.filter { it.isPartial }

    companion object {
        val NONE = CoverageSummary(emptyList())
    }
}

private fun CellRevision.queryCoverage() = ObservedCoverage(
    nominalStartUtc = key.startUtc,
    nominalEndUtcExclusive = key.endUtcExclusive,
    coverageStartUtc = observedWindow.coverageStartUtc,
    coverageEndUtcExclusive = observedWindow.coverageEndUtcExclusive,
    source = observedWindow.source,
)

fun coverageSummary(records: List<CellRevision>): CoverageSummary = CoverageSummary(
    records.map { it.queryCoverage() }
        .distinct()
        .sortedWith(compareBy<ObservedCoverage> { it.nominalStartUtc }.thenBy { it.coverageStartUtc }),
)

/** All amounts are device facts. Unknown is null and a reported zero is BigBytes.ZERO. */
data class DataQuality(
    val sourceStatus: SourceStatus,
    val coverageStatus: CoverageStatus,
    val consistency: Consistency,
    val gapCount: Int,
    val hasProvisionalValue: Boolean,
    val coverage: CoverageSummary = CoverageSummary.NONE,
) {
    val hasAcceptedEvidence: Boolean get() = sourceStatus != SourceStatus.UNKNOWN && coverageStatus == CoverageStatus.REPORTED

    /** True only when the accepted part of the range can explain the complete device total. */
    val rankingClosed: Boolean
        get() = sourceStatus == SourceStatus.OK &&
            coverageStatus == CoverageStatus.REPORTED &&
            gapCount == 0 &&
            !coverage.isPartial &&
            (consistency == Consistency.MATCHED || consistency == Consistency.DEVICE_GREATER)

    companion object {
        val UNKNOWN = DataQuality(
            sourceStatus = SourceStatus.UNKNOWN,
            coverageStatus = CoverageStatus.UNKNOWN,
            consistency = Consistency.NOT_ASSESSABLE,
            gapCount = 0,
            hasProvisionalValue = false,
        )
    }
}

fun aggregateQuality(records: List<CellRevision>, gapCount: Int, provisional: Boolean): DataQuality {
    if (records.isEmpty()) {
        return DataQuality.UNKNOWN.copy(gapCount = gapCount, hasProvisionalValue = provisional)
    }
    val sources = records.map { it.sourceStatus }
    val source = when {
        sources.all { it == SourceStatus.OK } -> SourceStatus.OK
        sources.all { it == SourceStatus.DENIED } -> SourceStatus.DENIED
        sources.all { it == SourceStatus.ERROR } -> SourceStatus.ERROR
        else -> SourceStatus.PARTIAL
    }
    val coverage = when {
        records.all { it.coverageStatus == CoverageStatus.REPORTED } -> CoverageStatus.REPORTED
        records.any { it.coverageStatus == CoverageStatus.UNKNOWN } -> CoverageStatus.UNKNOWN
        else -> CoverageStatus.KNOWN_UNCOVERED
    }
    val consistency = when {
        records.any { it.consistency == Consistency.UID_GREATER_CONFLICT } -> Consistency.UID_GREATER_CONFLICT
        records.any { it.consistency == Consistency.NOT_ASSESSABLE } -> Consistency.NOT_ASSESSABLE
        records.any { it.consistency == Consistency.DEVICE_GREATER } -> Consistency.DEVICE_GREATER
        else -> Consistency.MATCHED
    }
    return DataQuality(source, coverage, consistency, gapCount, provisional, coverageSummary(records))
}
