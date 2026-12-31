package dev.trafficlight.ledger.model

/** Shared presentation semantics used by both the app and the widget snapshot. */
object TrafficQualitySemantics {
    fun DataQuality.isPartialOrOpen(): Boolean =
        coverageStatus != CoverageStatus.REPORTED ||
            sourceStatus == SourceStatus.PARTIAL ||
            coverage.isPartial

    fun merge(first: DataQuality, second: DataQuality): DataQuality {
        val source = when {
            first.sourceStatus == second.sourceStatus -> first.sourceStatus
            else -> SourceStatus.PARTIAL
        }
        val coverageStatus = when {
            first.coverageStatus == CoverageStatus.REPORTED && second.coverageStatus == CoverageStatus.REPORTED ->
                CoverageStatus.REPORTED
            first.coverageStatus == CoverageStatus.KNOWN_UNCOVERED ||
                second.coverageStatus == CoverageStatus.KNOWN_UNCOVERED -> CoverageStatus.KNOWN_UNCOVERED
            else -> CoverageStatus.UNKNOWN
        }
        val consistency = when {
            first.consistency == Consistency.UID_GREATER_CONFLICT ||
                second.consistency == Consistency.UID_GREATER_CONFLICT -> Consistency.UID_GREATER_CONFLICT
            first.consistency == Consistency.NOT_ASSESSABLE ||
                second.consistency == Consistency.NOT_ASSESSABLE -> Consistency.NOT_ASSESSABLE
            first.consistency == Consistency.DEVICE_GREATER ||
                second.consistency == Consistency.DEVICE_GREATER -> Consistency.DEVICE_GREATER
            else -> Consistency.MATCHED
        }
        return DataQuality(
            sourceStatus = source,
            coverageStatus = coverageStatus,
            consistency = consistency,
            gapCount = maxOf(first.gapCount, second.gapCount),
            hasProvisionalValue = first.hasProvisionalValue || second.hasProvisionalValue,
            coverage = CoverageSummary((first.coverage.windows + second.coverage.windows).distinct()),
        )
    }

    fun isFirstPartial(meta: LedgerMeta, window: PeriodWindow, qualities: List<DataQuality>): Boolean {
        val startDay = meta.enabledAtUtc.atZone(meta.zoneId).toLocalDate()
        val windowFirstDay = window.startUtc.atZone(meta.zoneId).toLocalDate()
        val windowLastDay = window.endUtcExclusive.minusMillis(1).atZone(meta.zoneId).toLocalDate()
        if (startDay.isBefore(windowFirstDay) || startDay.isAfter(windowLastDay)) return false
        return qualities.any { quality ->
            quality.coverage.partialWindows.any {
                it.source == CoverageWindowSource.TRACKING_START || it.source == CoverageWindowSource.OPEN_TRACKING
            }
        }
    }
}
