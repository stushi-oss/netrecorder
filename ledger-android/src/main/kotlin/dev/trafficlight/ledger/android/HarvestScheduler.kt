package dev.trafficlight.ledger.android

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import dev.trafficlight.ledger.model.Trigger
import java.time.Clock
import java.time.Instant
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException

data class HarvestLaunch(val runId: String, val trigger: Trigger, val enqueuedAtUtc: Instant)

data class HarvestWorkSummary(
    val uniqueName: String,
    val state: String,
    val runAttemptCount: Int,
    val nextScheduleTimeMs: Long?,
    val runId: String?,
    val outcome: String?,
    val plannedCells: Int?,
    val observations: Int?,
)

/** Explicit trigger surface for later UI and Widget code. */
interface HarvestTrigger {
    suspend fun enqueue(trigger: Trigger = Trigger.WIDGET, source: String = "explicit"): HarvestLaunch
    suspend fun schedulePeriodic(intervalMinutes: Int = 360): HarvestLaunch
}

class HarvestScheduler(
    context: Context,
    private val journal: HarvestJournal,
    private val clock: Clock = Clock.systemUTC(),
) : HarvestTrigger {
    private val appContext = context.applicationContext
    private val workManager = WorkManager.getInstance(appContext)

    override suspend fun enqueue(trigger: Trigger, source: String): HarvestLaunch {
        require(trigger != Trigger.WORKER) { "WORKER trigger is reserved for HarvestWorker periodic/one-shot input" }
        val now = clock.instant()
        val launch = HarvestLaunch(UUID.randomUUID().toString(), trigger, now)
        journal.append(HarvestEnqueuedEvent(launch.runId, now, trigger, source, periodic = false))
        val request = OneTimeWorkRequestBuilder<HarvestWorker>()
            .setInputData(workerInput(launch.runId, trigger, now, periodic = false))
            .build()
        workManager.enqueueUniqueWork("ledger-harvest-${launch.runId}", ExistingWorkPolicy.KEEP, request).result.get()
        return launch
    }

    /** Explicit one-shot Worker entry used by diagnostics and later recovery UI. */
    suspend fun enqueueWorker(source: String = "one-shot-worker"): HarvestLaunch =
        enqueueWork(Trigger.WORKER, source, periodic = false)

    override suspend fun schedulePeriodic(intervalMinutes: Int): HarvestLaunch {
        CapturePolicy(periodicIntervalMinutes = intervalMinutes)
        val now = clock.instant()
        // The schedule id is stable for UPDATE. Each execution still receives a
        // distinct worker run id from HarvestWorker.
        val launch = HarvestLaunch("periodic", Trigger.WORKER, now)
        journal.append(HarvestEnqueuedEvent(launch.runId, now, Trigger.WORKER, "periodic-schedule", periodic = true))
        val request = PeriodicWorkRequestBuilder<HarvestWorker>(
            intervalMinutes.toLong(),
            TimeUnit.MINUTES,
        ).setInputData(workerInput(launch.runId, Trigger.WORKER, now, periodic = true)).build()
        workManager.enqueueUniquePeriodicWork(UNIQUE_PERIODIC_WORK, ExistingPeriodicWorkPolicy.UPDATE, request).result.get()
        return launch
    }

    /**
     * Widget redraws share one queued production harvest. This is still the
     * same HarvestWorker and coordinator; no second scheduler is created.
     */
    suspend fun enqueueWidgetRefresh(): HarvestLaunch {
        val now = clock.instant()
        val launch = HarvestLaunch(UUID.randomUUID().toString(), Trigger.WIDGET, now)
        journal.append(HarvestEnqueuedEvent(launch.runId, now, Trigger.WIDGET, "widget-coalesced", periodic = false))
        val request = OneTimeWorkRequestBuilder<HarvestWorker>()
            .setInputData(workerInput(launch.runId, Trigger.WIDGET, now, periodic = false))
            .build()
        workManager.enqueueUniqueWork(UNIQUE_WIDGET_REFRESH_WORK, ExistingWorkPolicy.KEEP, request).result.get()
        return launch
    }

    private suspend fun enqueueWork(trigger: Trigger, source: String, periodic: Boolean): HarvestLaunch {
        val now = clock.instant()
        val launch = HarvestLaunch(UUID.randomUUID().toString(), trigger, now)
        journal.append(HarvestEnqueuedEvent(launch.runId, now, trigger, source, periodic = periodic))
        val request = OneTimeWorkRequestBuilder<HarvestWorker>()
            .setInputData(workerInput(launch.runId, trigger, now, periodic = false))
            .build()
        workManager.enqueueUniqueWork("ledger-harvest-${launch.runId}", ExistingWorkPolicy.KEEP, request).result.get()
        return launch
    }

    suspend fun periodicSummary(): HarvestWorkSummary? {
        val info = workManager.getWorkInfosForUniqueWork(UNIQUE_PERIODIC_WORK).get().lastOrNull() ?: return null
        return summary(UNIQUE_PERIODIC_WORK, info)
    }

    suspend fun oneShotSummary(runId: String): HarvestWorkSummary? {
        val name = "ledger-harvest-$runId"
        val info = workManager.getWorkInfosForUniqueWork(name).get().lastOrNull() ?: return null
        return summary(name, info)
    }

    private fun summary(name: String, info: WorkInfo) = HarvestWorkSummary(
        uniqueName = name,
        state = info.state.name,
        runAttemptCount = info.runAttemptCount,
        nextScheduleTimeMs = info.takeIf { it.state == WorkInfo.State.ENQUEUED }?.nextScheduleTimeMillis,
        runId = info.outputData.getString(KEY_RUN_ID),
        outcome = info.outputData.getString(KEY_OUTCOME),
        plannedCells = info.outputData.getInt(KEY_PLANNED_CELLS, -1).takeIf { it >= 0 },
        observations = info.outputData.getInt(KEY_OBSERVATIONS, -1).takeIf { it >= 0 },
    )

    companion object {
        const val UNIQUE_PERIODIC_WORK = "traffic-light-ledger-android-harvest-v1"
        const val UNIQUE_WIDGET_REFRESH_WORK = "traffic-light-ledger-widget-refresh-v1"
        const val KEY_RUN_ID = "run_id"
        const val KEY_TRIGGER = "trigger"
        const val KEY_ENQUEUED_AT_UTC_MS = "enqueued_at_utc_ms"
        const val KEY_PERIODIC = "periodic"
        const val KEY_OUTCOME = "outcome"
        const val KEY_PLANNED_CELLS = "planned_cells"
        const val KEY_OBSERVATIONS = "observations"
        const val KEY_GAPS = "gaps"
        const val KEY_LATENCY_MS = "latency_ms"

        internal fun workerInput(runId: String, trigger: Trigger, enqueuedAt: Instant, periodic: Boolean) = Data.Builder()
            .putString(KEY_RUN_ID, runId)
            .putString(KEY_TRIGGER, trigger.name)
            .putLong(KEY_ENQUEUED_AT_UTC_MS, enqueuedAt.toEpochMilli())
            .putBoolean(KEY_PERIODIC, periodic)
            .build()
    }
}

class HarvestWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {
    override suspend fun doWork(): Result {
        val runtime = LedgerAndroidRuntime(applicationContext)
        val periodic = inputData.getBoolean(HarvestScheduler.KEY_PERIODIC, false)
        val inputRunId = inputData.getString(HarvestScheduler.KEY_RUN_ID)
        // A periodic request is reused by WorkManager. Each actual execution is
        // a distinct observation and therefore receives a distinct attempt id.
        val runId = if (periodic) UUID.randomUUID().toString() else inputRunId ?: UUID.randomUUID().toString()
        val trigger = runCatching {
            Trigger.valueOf(inputData.getString(HarvestScheduler.KEY_TRIGGER) ?: Trigger.WORKER.name)
        }.getOrDefault(Trigger.WORKER)
        val enqueuedAt = inputData.getLong(HarvestScheduler.KEY_ENQUEUED_AT_UTC_MS, 0L)
            .takeIf { it > 0L }?.let(Instant::ofEpochMilli)
        return try {
            val coordinator = runtime.coordinator()
            val report = coordinator.harvest(
                HarvestRequest(
                    trigger = trigger,
                    enqueuedAtUtc = enqueuedAt,
                    runId = runId,
                    workerAttempt = runAttemptCount,
                ),
            )
            HarvestCompletionHooks.notifyCompleted(report)
            Result.success(
                Data.Builder()
                    .putString(HarvestScheduler.KEY_RUN_ID, report.runId)
                    .putString(HarvestScheduler.KEY_OUTCOME, report.outcome.name)
                    .putInt(HarvestScheduler.KEY_PLANNED_CELLS, report.plannedCells)
                    .putInt(HarvestScheduler.KEY_OBSERVATIONS, report.observations)
                    .putInt(HarvestScheduler.KEY_GAPS, report.gapsSubmitted)
                    .putLong(HarvestScheduler.KEY_LATENCY_MS, report.latencyMs)
                    .build(),
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            try {
                runtime.journal.append(
                    HarvestResultEvent(
                        runId = runId,
                        occurredAtUtc = runtime.clock.instant(),
                        trigger = Trigger.WORKER,
                        outcome = "FATAL:${error.javaClass.simpleName}",
                        accessGranted = false,
                        plannedCells = 0,
                        observations = 0,
                        committed = 0,
                        idempotent = 0,
                        conflicts = 0,
                        attemptOnly = 0,
                        latencyMs = 0L,
                        enqueueLatencyMs = null,
                        detail = error.message?.take(240),
                    ),
                )
            } catch (_: Throwable) {
                // The WorkManager failure/retry remains authoritative even if
                // the diagnostic journal itself is unavailable.
            }
            // At most one system retry for an unhandled infrastructure error.
            if (runAttemptCount < 1) Result.retry() else Result.failure()
        }
    }
}
