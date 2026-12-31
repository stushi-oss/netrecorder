package dev.trafficlight.ledger.model

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

internal val UTC_LEDGER = LedgerId("ledger-test")

internal fun testMeta(zone: ZoneId = ZoneId.of("UTC")) = LedgerMeta(
    ledgerId = UTC_LEDGER,
    enabledAtUtc = Instant.parse("2026-01-01T00:00:00Z"),
    zoneId = zone,
    rulesVersion = 1,
    schemaVersion = 1,
)

internal fun submission(
    date: LocalDate,
    device: RawBytes?,
    components: List<RawComponent>?,
    transport: Transport = Transport.CELLULAR,
    grain: Grain = Grain.DAY,
    recordClass: RecordClass = RecordClass.ACCEPTED,
    source: SourceStatus = if (device != null || components != null) SourceStatus.OK else SourceStatus.DENIED,
    coverage: CoverageStatus = if (device != null || components != null) CoverageStatus.REPORTED else CoverageStatus.UNKNOWN,
    observedAt: Instant = Instant.parse("2026-03-02T01:00:00Z"),
    trigger: Trigger = Trigger.WORKER,
    durationMs: Long = 42,
    gaps: List<CoverageGap> = emptyList(),
    ledgerId: LedgerId = UTC_LEDGER,
    zone: ZoneId = ZoneId.of("UTC"),
    errorSummary: String? = null,
): CellSubmission {
    val (start, end) = when (grain) {
        Grain.DAY -> dayWindow(date, zone)
        Grain.HOUR -> date.atStartOfDay(zone).toInstant() to date.atStartOfDay(zone).plusHours(1).toInstant()
    }
    val attributions = components.orEmpty().map {
        if (it.rawUid == UidClassifier.UID_TETHERING) AttributionResolution.hotspot(it.rawUid)
        else if (it.rawUid < UidClassifier.FIRST_APPLICATION_UID) AttributionResolution.system(it.rawUid)
        else AttributionResolution.unmapped(it.rawUid)
    }
    return CellSubmission(
        ledgerId = ledgerId,
        recordClass = recordClass,
        key = CellKey(ledgerId, grain, start, end, transport),
        ledgerDay = date,
        observedAtUtc = observedAt,
        trigger = trigger,
        durationMs = durationMs,
        sourceStatus = source,
        coverageStatus = coverage,
        deviceBytes = device,
        components = components,
        attributions = attributions,
        errorSummary = errorSummary,
        gaps = gaps,
    )
}

internal fun submissionWithAttributions(
    date: LocalDate,
    device: RawBytes,
    components: List<RawComponent>,
    attributions: List<AttributionResolution>,
    recordClass: RecordClass = RecordClass.ACCEPTED,
    transport: Transport = Transport.CELLULAR,
    grain: Grain = Grain.DAY,
    observedAt: Instant = Instant.parse("2026-03-02T01:00:00Z"),
): CellSubmission = submission(date, device, components, transport, grain, recordClass, observedAt = observedAt)
    .copy(attributions = attributions)

internal fun CellSubmission.accepted(id: String = fingerprint.take(16)): CellRevision =
    toRevision(RevisionId("rev-$id"), SubmissionId("sub-$id"))

internal fun CellSubmission.provisional(id: String = fingerprint.take(16)): CellRevision =
    toRevision(RevisionId("prov-$id"), SubmissionId("sub-$id"))
