package dev.trafficlight.ledger.data

import dev.trafficlight.ledger.model.AttributionResolution
import dev.trafficlight.ledger.model.CellKey
import dev.trafficlight.ledger.model.CellSubmission
import dev.trafficlight.ledger.model.CoverageStatus
import dev.trafficlight.ledger.model.Grain
import dev.trafficlight.ledger.model.LedgerId
import dev.trafficlight.ledger.model.LedgerMeta
import dev.trafficlight.ledger.model.RawBytes
import dev.trafficlight.ledger.model.RawComponent
import dev.trafficlight.ledger.model.RecordClass
import dev.trafficlight.ledger.model.SourceStatus
import dev.trafficlight.ledger.model.Transport
import dev.trafficlight.ledger.model.Trigger
import dev.trafficlight.ledger.model.WeekStart
import dev.trafficlight.ledger.model.dayWindow
import dev.trafficlight.ledger.model.hourWindows
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

internal val LEDGER_ID = LedgerId("room-ledger")
internal val META = LedgerMeta(
    ledgerId = LEDGER_ID,
    enabledAtUtc = Instant.parse("2025-01-01T00:00:00Z"),
    zoneId = ZoneOffset.UTC,
    rulesVersion = RoomLedgerRepository.LEDGER_RULES_VERSION,
    schemaVersion = RoomLedgerRepository.LEDGER_SCHEMA_VERSION,
    weekStart = WeekStart.MONDAY,
)

internal data class ComponentSample(val rawUid: Int, val bytes: RawBytes, val attribution: AttributionResolution)

internal fun dataSubmission(
    date: LocalDate,
    device: RawBytes?,
    components: List<ComponentSample>?,
    recordClass: RecordClass = RecordClass.ACCEPTED,
    transport: Transport = Transport.CELLULAR,
    grain: Grain = Grain.DAY,
    observedAt: Instant = Instant.parse("2026-01-07T12:00:00Z"),
    source: SourceStatus = if (device != null || components != null) SourceStatus.OK else SourceStatus.DENIED,
    coverage: CoverageStatus = if (device != null || components != null) CoverageStatus.REPORTED else CoverageStatus.UNKNOWN,
    hourStart: Instant? = null,
    errorSummary: String? = null,
): CellSubmission {
    val bounds = when (grain) {
        Grain.DAY -> dayWindow(date, ZoneOffset.UTC)
        Grain.HOUR -> (hourStart ?: date.atStartOfDay(ZoneOffset.UTC).toInstant()) to (hourStart ?: date.atStartOfDay(ZoneOffset.UTC).toInstant()).plusSeconds(3600)
    }
    val raw = components?.map { RawComponent(it.rawUid, it.bytes) }
    return CellSubmission(
        ledgerId = LEDGER_ID,
        recordClass = recordClass,
        key = CellKey(LEDGER_ID, grain, bounds.first, bounds.second, transport),
        ledgerDay = date,
        observedAtUtc = observedAt,
        trigger = Trigger.WORKER,
        durationMs = 25,
        sourceStatus = source,
        coverageStatus = coverage,
        deviceBytes = device,
        components = raw,
        attributions = components?.map { it.attribution }.orEmpty(),
        errorSummary = errorSummary,
    )
}
