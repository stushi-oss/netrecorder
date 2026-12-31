package dev.trafficlight.app.data

import android.content.Context
import android.content.pm.PackageManager
import android.os.Process
import dev.trafficlight.app.domain.DashboardUiModel
import dev.trafficlight.app.domain.SubjectPresentation
import dev.trafficlight.app.domain.TrafficPresentationMapper
import dev.trafficlight.app.widget.WidgetSnapshotCoordinator
import dev.trafficlight.ledger.android.AndroidUsageAccess
import dev.trafficlight.ledger.android.HarvestHistoryItem
import dev.trafficlight.ledger.android.LedgerAndroidRuntime
import dev.trafficlight.ledger.android.UsageAccess
import dev.trafficlight.ledger.model.AppDetail
import dev.trafficlight.ledger.model.CoverageGap
import dev.trafficlight.ledger.model.IdentityKind
import dev.trafficlight.ledger.model.LedgerId
import dev.trafficlight.ledger.model.LedgerMeta
import dev.trafficlight.ledger.model.LedgerQueryEngine
import dev.trafficlight.ledger.model.LedgerReadStore
import dev.trafficlight.ledger.model.PeriodRequest
import dev.trafficlight.ledger.model.PeriodWindow
import dev.trafficlight.ledger.model.PresentationSelection
import dev.trafficlight.ledger.model.PresentationSnapshot
import dev.trafficlight.ledger.model.RangeKind
import dev.trafficlight.ledger.model.SubjectId
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class LedgerLoadRequest(
    val kind: RangeKind,
    val anchorLocalDate: java.time.LocalDate,
    val selectedSubjectId: String?,
)

data class LoadedTraffic(
    val meta: LedgerMeta,
    val dashboard: DashboardUiModel,
    val window: PeriodWindow,
)

data class RefreshResult(
    val outcome: String,
    val accessGranted: Boolean,
    val detail: String?,
    val completedAtUtc: Instant,
)

interface TrafficRepository {
    val clock: Clock
    suspend fun usageAccessGranted(): Boolean
    suspend fun existingMeta(): LedgerMeta?
    suspend fun initializeAndSchedule(): LedgerMeta
    suspend fun ensurePeriodicSchedule()
    suspend fun refresh(): RefreshResult
    suspend fun load(request: LedgerLoadRequest, accessPaused: Boolean): LoadedTraffic
    suspend fun recentHistory(): List<HarvestHistoryItem>
    suspend fun syncWidgetAccessState(granted: Boolean) {}
}

/**
 * Production adapter over Phase 1-3. Writes happen only through the existing
 * RoomLedgerRepository, LedgerAndroidRuntime and HarvestCoordinator.
 */
class RuntimeTrafficRepository(
    context: Context,
    private val runtime: LedgerAndroidRuntime = LedgerAndroidRuntime(context),
    private val access: UsageAccess = AndroidUsageAccess(context),
) : TrafficRepository {
    private val appContext = context.applicationContext
    private val packageManager: PackageManager = appContext.packageManager
    private val ledgerId = LedgerAndroidRuntime.PRIMARY_LEDGER

    override val clock: Clock get() = runtime.clock

    override suspend fun usageAccessGranted(): Boolean = withContext(Dispatchers.IO) { access.isGranted() }

    override suspend fun existingMeta(): LedgerMeta? = withContext(Dispatchers.IO) {
        runtime.repository.ledgerMeta(ledgerId)
    }

    override suspend fun initializeAndSchedule(): LedgerMeta = withContext(Dispatchers.IO) {
        val now = runtime.clock.instant()
        // enabledAt and zone are frozen from the authorization-success instant,
        // not from a previously rendered placeholder or a later system zone.
        val meta = runtime.initialize(
            ledgerId = ledgerId,
            enabledAtUtc = now,
            zoneId = ZoneId.systemDefault(),
        )
        runtime.scheduler.schedulePeriodic(DEFAULT_PERIODIC_MINUTES)
        meta
    }

    override suspend fun ensurePeriodicSchedule() = withContext(Dispatchers.IO) {
        val summary = runtime.scheduler.periodicSummary()
        if (summary == null || summary.state in setOf("CANCELLED", "FAILED")) {
            runtime.scheduler.schedulePeriodic(DEFAULT_PERIODIC_MINUTES)
        }
    }

    override suspend fun refresh(): RefreshResult = withContext(Dispatchers.IO) {
        val report = runtime.foregroundRefresh(ledgerId = ledgerId).refresh()
        RefreshResult(
            outcome = report.outcome.name,
            accessGranted = report.accessGranted,
            detail = report.detail,
            completedAtUtc = report.completedAtUtc,
        )
    }

    override suspend fun recentHistory(): List<HarvestHistoryItem> = withContext(Dispatchers.IO) {
        runtime.recentHarvestResults()
    }

    override suspend fun syncWidgetAccessState(granted: Boolean) {
        withContext(Dispatchers.IO) { WidgetSnapshotCoordinator(appContext).syncAccessState(granted) }
    }

    override suspend fun load(request: LedgerLoadRequest, accessPaused: Boolean): LoadedTraffic =
        withContext(Dispatchers.IO) {
            val meta = runtime.repository.ledgerMeta(ledgerId)
                ?: error("账本尚未开始记录")
            val now = runtime.clock.instant()
            // One cache pins every read used by overview, trend, ranking and
            // detail. The engine remains the sole implementation of semantics.
            val pinned = RevisionPinnedReadStore(runtime.repository)
            val engine = LedgerQueryEngine(pinned) { now }
            val periodRequest = PeriodRequest(request.kind, request.anchorLocalDate, ledgerId)
            val window = engine.resolve(periodRequest)
            val overview = engine.overview(window)
            val trend = engine.trend(window)
            val ranking = engine.ranking(window)
            val selected = request.selectedSubjectId?.let(::SubjectId)
            val detail: AppDetail? = selected?.let { subject ->
                if (ranking.rows.any { it.subject.subjectId == subject && it.subject.kind == dev.trafficlight.ledger.model.SubjectKind.APPLICATION } ||
                    runtime.repository.appIdentity(subject)?.kind == IdentityKind.APPLICATION
                ) engine.appDetail(window, subject) else null
            }
            val presentations = linkedMapOf<SubjectId, SubjectPresentation>()
            for (row in ranking.rows) {
                val subject = row.subject.subjectId ?: continue
                if (row.subject.kind != dev.trafficlight.ledger.model.SubjectKind.APPLICATION) continue
                val snapshots = pinned.presentationSnapshots(subject)
                val historical = PresentationSelection.at(subject, snapshots, window.asOfUtc)
                val identity = runtime.repository.appIdentity(subject)
                val currentUser = Process.myUid() / 100_000
                val packageName = identity
                    ?.takeIf { it.kind == IdentityKind.APPLICATION && it.androidUserId == currentUser }
                    ?.stableKey
                    ?.substringAfter(':', missingDelimiterValue = "")
                    ?.takeIf { it.isNotBlank() }
                    ?.takeIf { packageExists(it) }
                val label = historical.label ?: packageName?.let(::currentApplicationLabel)
                presentations[subject] = SubjectPresentation(label = label, currentPackageName = packageName)
            }
            val dashboard = TrafficPresentationMapper.map(
                meta = meta,
                overview = overview,
                trend = trend,
                ranking = ranking,
                detail = detail,
                presentations = presentations,
                accessPaused = accessPaused,
            )
            LoadedTraffic(meta = meta, dashboard = dashboard, window = window)
        }

    private fun packageExists(packageName: String): Boolean = try {
        @Suppress("DEPRECATION")
        packageManager.getApplicationInfo(packageName, 0)
        true
    } catch (_: PackageManager.NameNotFoundException) {
        false
    }

    private fun currentApplicationLabel(packageName: String): String? = try {
        @Suppress("DEPRECATION")
        val info = packageManager.getApplicationInfo(packageName, 0)
        packageManager.getApplicationLabel(info)?.toString()?.trim()?.takeIf { it.isNotEmpty() }
    } catch (_: PackageManager.NameNotFoundException) {
        null
    }

    private companion object {
        const val DEFAULT_PERIODIC_MINUTES = 360
    }
}

/**
 * Ensures all QueryEngine facets observe the canonical rows from one pinned
 * read pass. No values are computed here; queries and quality stay in model.
 */
private class RevisionPinnedReadStore(private val delegate: LedgerReadStore) : LedgerReadStore {
    private data class RangeKey(val start: Instant, val end: Instant)

    private val accepted = ConcurrentHashMap<RangeKey, List<dev.trafficlight.ledger.model.CellRevision>>()
    private val provisional = ConcurrentHashMap<RangeKey, List<dev.trafficlight.ledger.model.CellRevision>>()
    private val gaps = ConcurrentHashMap<RangeKey, List<CoverageGap>>()
    private val presentations = ConcurrentHashMap<SubjectId, List<PresentationSnapshot>>()

    override suspend fun ledgerMeta(ledgerId: LedgerId): LedgerMeta? = delegate.ledgerMeta(ledgerId)

    override suspend fun earliestEvidenceStart(ledgerId: LedgerId): Instant? =
        delegate.earliestEvidenceStart(ledgerId)

    override suspend fun acceptedCells(
        ledgerId: LedgerId,
        startUtc: Instant,
        endUtcExclusive: Instant,
    ): List<dev.trafficlight.ledger.model.CellRevision> {
        val key = RangeKey(startUtc, endUtcExclusive)
        accepted[key]?.let { return it }
        return delegate.acceptedCells(ledgerId, startUtc, endUtcExclusive).also { accepted[key] = it }
    }

    override suspend fun provisionalCells(
        ledgerId: LedgerId,
        startUtc: Instant,
        endUtcExclusive: Instant,
    ): List<dev.trafficlight.ledger.model.CellRevision> {
        val key = RangeKey(startUtc, endUtcExclusive)
        provisional[key]?.let { return it }
        return delegate.provisionalCells(ledgerId, startUtc, endUtcExclusive).also { provisional[key] = it }
    }

    override suspend fun coverageGaps(
        ledgerId: LedgerId,
        startUtc: Instant,
        endUtcExclusive: Instant,
    ): List<CoverageGap> {
        val key = RangeKey(startUtc, endUtcExclusive)
        gaps[key]?.let { return it }
        return delegate.coverageGaps(ledgerId, startUtc, endUtcExclusive).also { gaps[key] = it }
    }

    override suspend fun presentationSnapshots(subjectId: SubjectId): List<PresentationSnapshot> {
        presentations[subjectId]?.let { return it }
        return delegate.presentationSnapshots(subjectId).also { presentations[subjectId] = it }
    }
}
