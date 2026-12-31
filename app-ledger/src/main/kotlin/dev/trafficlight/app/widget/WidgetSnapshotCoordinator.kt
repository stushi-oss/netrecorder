package dev.trafficlight.app.widget

import android.content.Context
import dev.trafficlight.ledger.android.AndroidUsageAccess
import dev.trafficlight.ledger.android.HarvestOutcome
import dev.trafficlight.ledger.android.HarvestReport
import dev.trafficlight.ledger.android.LedgerAndroidRuntime
import dev.trafficlight.ledger.android.UsageAccess
import dev.trafficlight.ledger.model.WidgetRefreshAttempt
import dev.trafficlight.ledger.model.WidgetRefreshOutcome
import dev.trafficlight.ledger.model.WidgetSnapshotFactory
import java.io.File
import java.time.Clock
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Bridges the existing ledger runtime to the snapshot store. It uses the
 * foreground refresh or the existing coalesced HarvestWorker; it never scans
 * NetworkStats or copies aggregation rules in the widget.
 */
class WidgetSnapshotCoordinator(
    context: Context,
    private val runtimeProvider: () -> LedgerAndroidRuntime = { LedgerAndroidRuntime(context) },
    private val access: UsageAccess = AndroidUsageAccess(context),
    private val store: WidgetSnapshotStore = WidgetSnapshotStore(File(context.applicationContext.filesDir, STATE_DIR)),
) {
    private val appContext = context.applicationContext
    private val runtime by lazy(runtimeProvider)
    private val clock: Clock get() = runtime.clock

    /** Called after a widget has rendered its previous snapshot. */
    suspend fun onWidgetRequested() {
        var published = false
        var enqueueHarvest = false
        mutation.withLock {
            if (!store.tryClaimRefresh(clock.millis(), REQUEST_COALESCE_MS)) return@withLock
            val granted = accessGranted()
            val meta = runtime.repository.ledgerMeta(LedgerAndroidRuntime.PRIMARY_LEDGER)
            val now = clock.instant()
            published = publishLocked(
                meta = meta,
                now = now,
                accessPaused = !granted,
                attempt = if (granted) null else WidgetRefreshAttempt(WidgetRefreshOutcome.DENIED, now),
                markSuccess = false,
            )
            // A denied/uninitialized account never schedules a capture. An
            // authorized ledger reuses the sole HarvestWorker and coordinator.
            enqueueHarvest = granted && meta != null
        }
        // Glance update launches a new session; never hold the snapshot lock
        // while waiting for launcher/session scheduling.
        if (published) updateAllTrafficWidgets(appContext)
        if (enqueueHarvest) runtime.scheduler.enqueueWidgetRefresh()
    }

    /** Foreground refresh and HarvestWorker both arrive through this hook. */
    suspend fun onHarvestCompleted(report: HarvestReport) {
        val published = mutation.withLock {
            val meta = runtime.repository.ledgerMeta(LedgerAndroidRuntime.PRIMARY_LEDGER)
            val outcome = when (report.outcome) {
                HarvestOutcome.COMPLETE, HarvestOutcome.PARTIAL, HarvestOutcome.NO_WORK -> WidgetRefreshOutcome.SUCCESS
                HarvestOutcome.DENIED -> WidgetRefreshOutcome.DENIED
                HarvestOutcome.ERROR -> WidgetRefreshOutcome.ERROR
                HarvestOutcome.CLOCK_REGRESSION -> WidgetRefreshOutcome.CLOCK_REGRESSION
            }
            publishLocked(
                meta = meta,
                now = report.completedAtUtc,
                accessPaused = report.outcome == HarvestOutcome.DENIED || !report.accessGranted,
                attempt = WidgetRefreshAttempt(outcome, report.completedAtUtc),
                markSuccess = outcome == WidgetRefreshOutcome.SUCCESS,
            )
        }
        if (published) updateAllTrafficWidgets(appContext)
    }

    /** ViewModel permission checks call this so revoke/restore is visible even when refresh is skipped. */
    suspend fun syncAccessState(granted: Boolean) {
        if (granted) return
        val published = mutation.withLock {
            val meta = runtime.repository.ledgerMeta(LedgerAndroidRuntime.PRIMARY_LEDGER)
            val now = clock.instant()
            publishLocked(
                meta = meta,
                now = now,
                accessPaused = true,
                attempt = WidgetRefreshAttempt(WidgetRefreshOutcome.DENIED, now),
                markSuccess = false,
            )
        }
        if (published) updateAllTrafficWidgets(appContext)
    }

    private suspend fun publishLocked(
        meta: dev.trafficlight.ledger.model.LedgerMeta?,
        now: java.time.Instant,
        accessPaused: Boolean,
        attempt: WidgetRefreshAttempt?,
        markSuccess: Boolean,
    ): Boolean {
        val generation = store.claimGeneration()
        val snapshot = WidgetSnapshotFactory.build(
            meta = meta,
            store = runtime.repository,
            nowUtc = now,
            accessPaused = accessPaused,
            generation = generation,
            previous = store.read(),
            attempt = attempt,
            markSuccess = markSuccess,
        )
        return store.publishIfNewer(snapshot)
    }

    private suspend fun accessGranted(): Boolean = runCatching { access.isGranted() }.getOrDefault(false)

    companion object {
        const val STATE_DIR = "widget-state"
        const val REQUEST_COALESCE_MS = 5_000L
        private val mutation = Mutex()
    }
}
