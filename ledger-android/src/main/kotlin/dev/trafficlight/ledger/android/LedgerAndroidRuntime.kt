package dev.trafficlight.ledger.android

import android.content.Context
import dev.trafficlight.ledger.data.LedgerDatabase
import dev.trafficlight.ledger.data.LedgerRowCounts
import dev.trafficlight.ledger.data.RoomLedgerRepository
import dev.trafficlight.ledger.model.AppDetail
import dev.trafficlight.ledger.model.CellRevision
import dev.trafficlight.ledger.model.CoverageGap
import dev.trafficlight.ledger.model.LedgerId
import dev.trafficlight.ledger.model.LedgerMeta
import dev.trafficlight.ledger.model.LedgerQueryEngine
import dev.trafficlight.ledger.model.PeriodRequest
import dev.trafficlight.ledger.model.RangeKind
import dev.trafficlight.ledger.model.RankingResult
import dev.trafficlight.ledger.model.SubjectKind
import dev.trafficlight.ledger.model.SubjectId
import dev.trafficlight.ledger.model.TrafficOverview
import dev.trafficlight.ledger.model.Trigger
import dev.trafficlight.ledger.model.WeekStart
import java.time.Clock
import java.time.Instant
import java.time.ZoneId

data class CaptureDiagnosticSnapshot(
    val meta: LedgerMeta,
    val rowCounts: LedgerRowCounts,
    val overview: TrafficOverview,
    val ranking: RankingResult,
    val detail: AppDetail?,
    val recentAccepted: List<CellRevision>,
    val recentProvisional: List<CellRevision>,
    val gaps: List<CoverageGap>,
    val periodicWork: HarvestWorkSummary?,
    val journalTail: List<String>,
)

/** One durable harvest result, reduced to the facts needed by the product UI. */
data class HarvestHistoryItem(
    val occurredAtUtc: Instant,
    val trigger: String,
    val outcome: String,
    val accessGranted: Boolean,
    val observableViewCount: Int,
    val committedCount: Int,
    val gapCount: Int,
    val detail: String?,
)

class LedgerAndroidRuntime(
    context: Context,
    val clock: Clock = Clock.systemUTC(),
) {
    private val appContext = context.applicationContext
    val database: LedgerDatabase = LedgerDatabase.open(appContext)
    val repository = RoomLedgerRepository(database)
    val journal: HarvestJournal = FileHarvestJournal(appContext)
    private val checkpoints: HarvestCheckpointStore = AndroidHarvestCheckpointStore(appContext)
    val queryEngine = LedgerQueryEngine(repository) { clock.instant() }
    val scheduler = HarvestScheduler(appContext, journal, clock)

    suspend fun initialize(
        ledgerId: LedgerId = PRIMARY_LEDGER,
        enabledAtUtc: Instant = Instant.ofEpochMilli(clock.millis()),
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): LedgerMeta {
        repository.initializeLedger(
            LedgerMeta(
                ledgerId = ledgerId,
                enabledAtUtc = Instant.ofEpochMilli(enabledAtUtc.toEpochMilli()),
                zoneId = zoneId,
                rulesVersion = RoomLedgerRepository.LEDGER_RULES_VERSION,
                schemaVersion = RoomLedgerRepository.LEDGER_SCHEMA_VERSION,
                weekStart = WeekStart.MONDAY,
            ),
        )
        return requireNotNull(repository.ledgerMeta(ledgerId)) { "ledger metadata was not persisted" }
    }

    suspend fun meta(ledgerId: LedgerId = PRIMARY_LEDGER): LedgerMeta =
        repository.ledgerMeta(ledgerId) ?: initialize(ledgerId)

    suspend fun coordinator(
        policy: CapturePolicy = CapturePolicy(),
        ledgerId: LedgerId = PRIMARY_LEDGER,
    ): HarvestCoordinator {
        val meta = meta(ledgerId)
        val packageReader = AndroidPackageReader(appContext)
        val synchronizer = IdentitySynchronizer(RoomInstallationDirectory(repository))
        return HarvestCoordinator(
            meta = meta,
            readStore = repository,
            writeStore = repository,
            gateway = AndroidNetworkStatsGateway(appContext),
            usageAccess = AndroidUsageAccess(appContext),
            inventoryCollector = AppInventoryCollector(packageReader, synchronizer),
            journal = journal,
            checkpoints = checkpoints,
            policy = policy,
            clock = clock,
        )
    }

    suspend fun nextDueCells(
        nowUtc: Instant = clock.instant(),
        policy: CapturePolicy = CapturePolicy(),
        ledgerId: LedgerId = PRIMARY_LEDGER,
    ): CapturePlan = CapturePlanner(meta(ledgerId), policy).plan(nowUtc, repository)

    suspend fun foregroundRefresh(
        policy: CapturePolicy = CapturePolicy(),
        ledgerId: LedgerId = PRIMARY_LEDGER,
    ): ForegroundRefresh = ForegroundRefresh(coordinator(policy, ledgerId))

    suspend fun retentionController(
        policy: CapturePolicy = CapturePolicy(),
        ledgerId: LedgerId = PRIMARY_LEDGER,
    ): RetentionController {
        val meta = meta(ledgerId)
        return RetentionController(repository, RetentionExecutor(database, meta), meta)
    }

    suspend fun diagnosticSnapshot(
        nowUtc: Instant = clock.instant(),
        ledgerId: LedgerId = PRIMARY_LEDGER,
        detailSubject: SubjectId? = null,
    ): CaptureDiagnosticSnapshot {
        val meta = meta(ledgerId)
        val today = nowUtc.atZone(meta.zoneId).toLocalDate()
        val request = PeriodRequest(RangeKind.DAY, today, ledgerId)
        val window = queryEngine.resolve(request)
        val overview = queryEngine.overview(window)
        val ranking = queryEngine.ranking(window)
        val subject = detailSubject ?: ranking.rows.firstOrNull { it.subject.kind == SubjectKind.APPLICATION }?.subject?.subjectId
        val detail = subject?.let { queryEngine.appDetail(window, it) }
        val accepted = repository.acceptedCells(ledgerId, meta.enabledAtUtc, nowUtc.plusMillis(1))
            .sortedByDescending { it.observedAtUtc }
            .take(16)
        val provisional = repository.provisionalCells(ledgerId, nowUtc.minusSeconds(172_800), nowUtc.plusMillis(1))
            .sortedByDescending { it.observedAtUtc }
            .take(8)
        val gaps = repository.coverageGaps(ledgerId, nowUtc.minusSeconds(172_800), nowUtc.plusMillis(1))
            .sortedByDescending { it.observedAtUtc }
            .take(32)
        return CaptureDiagnosticSnapshot(
            meta = meta,
            rowCounts = repository.rowCounts(),
            overview = overview,
            ranking = ranking,
            detail = detail,
            recentAccepted = accepted,
            recentProvisional = provisional,
            gaps = gaps,
            periodicWork = scheduler.periodicSummary(),
            journalTail = journal.recentRawLines(24),
        )
    }

    /**
     * Reads only the bounded diagnostic journal written by the existing
     * coordinator. This does not query or alter the ledger.
     */
    suspend fun recentHarvestResults(limit: Int = 8): List<HarvestHistoryItem> {
        require(limit in 1..32)
        val lines = journal.recentRawLines(limit = 400).asReversed()
        val results = mutableListOf<HarvestHistoryItem>()
        for (line in lines) {
            val fields = line.split('\t').mapNotNull { token ->
                val split = token.indexOf('=')
                if (split <= 0) null else token.substring(0, split) to token.substring(split + 1)
            }.toMap()
            if (fields["event"] != "result") continue
            val at = fields["at"]?.let { runCatching { Instant.parse(it) }.getOrNull() } ?: continue
            results += HarvestHistoryItem(
                occurredAtUtc = at,
                trigger = fields["trigger"] ?: "UNKNOWN",
                outcome = fields["outcome"] ?: "UNKNOWN",
                accessGranted = fields["accessGranted"]?.toBooleanStrictOrNull() ?: false,
                observableViewCount = fields["observations"]?.toIntOrNull() ?: 0,
                committedCount = fields["committed"]?.toIntOrNull() ?: 0,
                gapCount = fields["gapsSubmitted"]?.toIntOrNull() ?: 0,
                detail = fields["detail"]?.let { value -> value.takeUnless { it == "-" || it.isBlank() } },
            )
            if (results.size == limit) break
        }
        return results
    }

    companion object {
        val PRIMARY_LEDGER = LedgerId("primary-ledger")
    }
}
