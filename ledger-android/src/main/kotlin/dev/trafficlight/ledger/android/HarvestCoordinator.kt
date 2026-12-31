package dev.trafficlight.ledger.android

import dev.trafficlight.ledger.model.AttributionResolution
import dev.trafficlight.ledger.model.CellRevision
import dev.trafficlight.ledger.model.CellSubmission
import dev.trafficlight.ledger.model.CommitPolicy
import dev.trafficlight.ledger.model.CommitResult
import dev.trafficlight.ledger.model.Consistency
import dev.trafficlight.ledger.model.CoverageGap
import dev.trafficlight.ledger.model.CoverageStatus
import dev.trafficlight.ledger.model.GapId
import dev.trafficlight.ledger.model.Grain
import dev.trafficlight.ledger.model.LedgerId
import dev.trafficlight.ledger.model.LedgerMeta
import dev.trafficlight.ledger.model.LedgerReadStore
import dev.trafficlight.ledger.model.LedgerWriteStore
import dev.trafficlight.ledger.model.ObservedWindow
import dev.trafficlight.ledger.model.RawBytes
import dev.trafficlight.ledger.model.RawComponent
import dev.trafficlight.ledger.model.Reconciler
import dev.trafficlight.ledger.model.RecordClass
import dev.trafficlight.ledger.model.SourceStatus
import dev.trafficlight.ledger.model.Transport
import dev.trafficlight.ledger.model.Trigger
import dev.trafficlight.ledger.model.hourWindows
import java.time.Clock
import java.time.Instant
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

fun interface RetrySleeper {
    suspend fun sleep(millis: Long)
}

data class HarvestRequest(
    val trigger: Trigger,
    val enqueuedAtUtc: Instant? = null,
    val runId: String = UUID.randomUUID().toString(),
    val workerAttempt: Int = 0,
)

enum class HarvestOutcome { COMPLETE, PARTIAL, DENIED, ERROR, CLOCK_REGRESSION, NO_WORK }

data class HarvestReport(
    val runId: String,
    val trigger: Trigger,
    val outcome: HarvestOutcome,
    val accessGranted: Boolean,
    val plannedCells: Int,
    val observations: Int,
    val committed: Int,
    val canonicalInserted: Int,
    val canonicalReplaced: Int,
    val provisionalUpdated: Int,
    val idempotent: Int,
    val conflictsQueued: Int,
    val attemptsOnly: Int,
    val gapsSubmitted: Int,
    val failedCells: Int,
    val startedAtUtc: Instant,
    val completedAtUtc: Instant,
    val latencyMs: Long,
    val enqueueLatencyMs: Long?,
    val detail: String? = null,
)

/**
 * The single idempotent coordinator for foreground, widget, manual, and
 * WorkManager triggers. All captures pass through the same durable Phase 1
 * submission contract.
 */
class HarvestCoordinator(
    private val meta: LedgerMeta,
    private val readStore: LedgerReadStore,
    private val writeStore: LedgerWriteStore,
    private val gateway: NetworkStatsGateway,
    private val usageAccess: UsageAccess,
    private val inventoryCollector: InventoryCollector,
    private val journal: HarvestJournal,
    private val checkpoints: HarvestCheckpointStore,
    private val policy: CapturePolicy,
    private val clock: Clock = Clock.systemUTC(),
    private val sleeper: RetrySleeper = RetrySleeper { delay(it) },
) {
    private val planner = CapturePlanner(meta, policy)
    private val mutex = mutexFor(meta.ledgerId)

    suspend fun harvest(request: HarvestRequest): HarvestReport = mutex.withLock {
        val started = clock.instant()
        appendQuietly(
            HarvestTriggeredEvent(
                runId = request.runId,
                occurredAtUtc = started,
                trigger = request.trigger,
                enqueuedAtUtc = request.enqueuedAtUtc,
                workerAttempt = request.workerAttempt,
            ),
        )
        val previousWall = checkpoints.lastWallObservedAt()
        if (started.isBefore(meta.enabledAtUtc) || (previousWall != null && started.isBefore(previousWall))) {
            return@withLock clockRegression(request, started, previousWall)
        }

        val plan = planner.plan(started, readStore)
        val inventory = try {
            // Presentation snapshot keys are stored at the same millisecond
            // precision as every other durable capture observation.
            inventoryCollector.collect(Instant.ofEpochMilli(started.toEpochMilli()))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            failedInventory(started, error.describe())
        }
        val resolver = WindowAttributionResolver(inventory)
        val granted = try {
            usageAccess.isGranted()
        } catch (error: Throwable) {
            false
        }
        val counters = MutableCounters()
        var lastObservedMs = Long.MIN_VALUE
        fun nextObservedAt(): Instant {
            val next = maxOf(clock.millis(), lastObservedMs + 1L)
            lastObservedMs = next
            return Instant.ofEpochMilli(next)
        }

        var sawDenied = !granted
        var sawPartial = false
        var sawError = false
        var sawOk = false
        for (candidate in plan.candidates) {
                val transport = candidate.key.transport
                if (!granted) {
                    val observed = nextObservedAt()
                    val submission = deniedSubmission(candidate, transport, observed, request, attempt = 1)
                    commitAndRecord(request, submission, "denied", false, counters)
                    continue
                }
                var attempt = 1
                while (true) {
                    val query = NetworkQuery(transport, candidate.queryStartUtc, candidate.queryEndUtcExclusive)
                    val snapshot = try {
                        gateway.query(query)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: Throwable) {
                        TransportObservation(
                            query = query,
                            device = QueryOutcome.Error(error.describe()),
                            deviceElapsedMs = 0L,
                            uid = QueryOutcome.Error(error.describe()),
                            uidElapsedMs = 0L,
                        )
                    }
                    val observed = nextObservedAt()
                    val isFinalAttempt = attempt >= policy.maxAttemptsPerCell
                    val submission = observedSubmission(
                        candidate = candidate,
                        snapshot = snapshot,
                        observedAt = observed,
                        request = request,
                        resolver = resolver,
                        attempt = attempt,
                        isFinalAttempt = isFinalAttempt,
                    )
                    val retry = !isFinalAttempt && shouldRetry(submission)
                    val commit = runCatching {
                        writeStore.submit(submission, CommitPolicy(requireExplicitLateResolution = true))
                    }.getOrElse { error ->
                        if (error is CancellationException) throw error
                        counters.failedCells += 1
                        sawError = true
                        appendQuietly(
                            HarvestObservationEvent(
                                runId = request.runId,
                                occurredAtUtc = clock.instant(),
                                cell = candidate.key.storageKey,
                                transport = transport.name,
                                attempt = attempt,
                                sourceStatus = submission.sourceStatus.name,
                                consistency = submission.reconciliation.consistency.name,
                                devicePresent = submission.deviceBytes != null,
                                componentCount = submission.components?.size ?: 0,
                                elapsedMs = submission.durationMs,
                                commit = "failed:${error.javaClass.simpleName}",
                                retryScheduled = false,
                            ),
                        )
                        null
                    }
                    if (commit != null) {
                        count(commit, counters)
                        if (snapshot.device is QueryOutcome.Present && snapshot.uid is QueryOutcome.Present) {
                            try {
                                writeStore.resolveRecoveredGaps(
                                    meta.ledgerId,
                                    candidate.queryStartUtc,
                                    candidate.queryEndUtcExclusive,
                                    transport,
                                )
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (_: Throwable) {
                                // The observation itself is already durable. A
                                // failed gap cleanup is retried by the planner
                                // on a later successful capture of this window.
                            }
                        }
                        appendQuietly(
                            HarvestObservationEvent(
                                runId = request.runId,
                                occurredAtUtc = clock.instant(),
                                cell = candidate.key.storageKey,
                                transport = transport.name,
                                attempt = attempt,
                                sourceStatus = submission.sourceStatus.name,
                                consistency = submission.reconciliation.consistency.name,
                                devicePresent = submission.deviceBytes != null,
                                componentCount = submission.components?.size ?: 0,
                                elapsedMs = submission.durationMs,
                                commit = commit.label(),
                                retryScheduled = retry,
                            ),
                        )
                    }
                    counters.observations += 1
                    counters.gapsSubmitted += submission.gaps.size
                    if (submission.sourceStatus == SourceStatus.DENIED) {
                        sawDenied = true
                    } else if (submission.sourceStatus != SourceStatus.OK) {
                        sawPartial = sawPartial || submission.sourceStatus == SourceStatus.PARTIAL
                        sawError = sawError || submission.sourceStatus == SourceStatus.ERROR
                    } else {
                        sawOk = true
                    }
                    if (!retry) break
                    if (policy.retryDelayMs > 0L) sleeper.sleep(policy.retryDelayMs)
                    attempt += 1
        }
        }

        val completed = clock.instant()
        val outcome = when {
            plan.candidates.isEmpty() -> HarvestOutcome.NO_WORK
            !granted || (sawDenied && !sawOk && counters.observations > 0 && !sawPartial && !sawError) -> HarvestOutcome.DENIED
            counters.failedCells > 0 -> HarvestOutcome.ERROR
            sawError && !sawOk && !sawDenied && !sawPartial -> HarvestOutcome.ERROR
            sawPartial || sawDenied || sawError -> HarvestOutcome.PARTIAL
            else -> HarvestOutcome.COMPLETE
        }
        val report = HarvestReport(
            runId = request.runId,
            trigger = request.trigger,
            outcome = outcome,
            accessGranted = granted,
            plannedCells = plan.candidates.size,
            observations = counters.observations,
            committed = counters.committed,
            canonicalInserted = counters.inserted,
            canonicalReplaced = counters.replaced,
            provisionalUpdated = counters.provisional,
            idempotent = counters.idempotent,
            conflictsQueued = counters.conflicts,
            attemptsOnly = counters.attemptOnly,
            gapsSubmitted = counters.gapsSubmitted,
            failedCells = counters.failedCells,
            startedAtUtc = started,
            completedAtUtc = completed,
            latencyMs = (completed.toEpochMilli() - started.toEpochMilli()).coerceAtLeast(0L),
            enqueueLatencyMs = enqueueLatency(request.enqueuedAtUtc, started),
            detail = "missing=${plan.missingClosedCells}, gaps=${plan.recoverableGaps}, rechecks=${plan.recentRechecks}, omitted=${plan.omittedByBound}",
        )
        appendResult(report)
        val safeNow = maxOf(started, previousWall ?: started, completed)
        checkpoints.writeLastWallObservedAt(safeNow)
        report
    }

    private suspend fun commitAndRecord(
        request: HarvestRequest,
        submission: CellSubmission,
        commitLabel: String,
        retry: Boolean,
        counters: MutableCounters,
    ) {
        val commit = writeStore.submit(submission, CommitPolicy(requireExplicitLateResolution = true))
        count(commit, counters)
        counters.observations += 1
        counters.gapsSubmitted += submission.gaps.size
        appendQuietly(
            HarvestObservationEvent(
                runId = request.runId,
                occurredAtUtc = clock.instant(),
                cell = submission.key.storageKey,
                transport = submission.key.transport.name,
                attempt = 1,
                sourceStatus = submission.sourceStatus.name,
                consistency = submission.reconciliation.consistency.name,
                devicePresent = false,
                componentCount = 0,
                elapsedMs = 0L,
                commit = commit.label(),
                retryScheduled = retry,
            ),
        )
    }

    private suspend fun observedSubmission(
        candidate: CaptureCandidate,
        snapshot: TransportObservation,
        observedAt: Instant,
        request: HarvestRequest,
        resolver: WindowAttributionResolver,
        attempt: Int,
        isFinalAttempt: Boolean,
    ): CellSubmission {
        val deviceBytes = (snapshot.device as? QueryOutcome.Present)?.value
        val devicePresent = deviceBytes != null
        val uidPresentValue = (snapshot.uid as? QueryOutcome.Present)?.value
        val uidPartialValue = (snapshot.uid as? QueryOutcome.Error)?.partial
        val components: List<RawComponent>? = uidPresentValue?.components ?: uidPartialValue?.components
        val uidSuccess = uidPresentValue != null
        val reconciliation = Reconciler.reconcile(deviceBytes, components)
        val bothSucceeded = devicePresent && uidSuccess
        val emptyBackfill = bothSucceeded && candidate.reason in setOf(CandidateReason.BACKFILL_HOUR, CandidateReason.BACKFILL_DAY) &&
            deviceBytes == RawBytes.ZERO && components.orEmpty().isEmpty()
        val conflict = bothSucceeded && reconciliation.consistency == Consistency.UID_GREATER_CONFLICT

        val source = when {
            bothSucceeded && (conflict || emptyBackfill) -> SourceStatus.PARTIAL
            bothSucceeded -> SourceStatus.OK
            !devicePresent && components == null &&
                snapshot.device is QueryOutcome.Denied && snapshot.uid is QueryOutcome.Denied -> SourceStatus.DENIED
            devicePresent || components != null || uidSuccess || snapshot.device is QueryOutcome.Present || snapshot.uid is QueryOutcome.Present ->
                SourceStatus.PARTIAL
            snapshot.device is QueryOutcome.Error && snapshot.uid is QueryOutcome.Error -> SourceStatus.ERROR
            else -> SourceStatus.PARTIAL
        }
        val coverage = when {
            bothSucceeded && !emptyBackfill -> CoverageStatus.REPORTED
            devicePresent || components != null -> CoverageStatus.REPORTED
            source == SourceStatus.DENIED -> CoverageStatus.KNOWN_UNCOVERED
            else -> CoverageStatus.UNKNOWN
        }
        val attributions: List<AttributionResolution> = components.orEmpty().map { component ->
            resolver.resolve(component.rawUid, candidate.queryStartUtc, candidate.queryEndUtcExclusive)
        }
        val gaps = mutableListOf<CoverageGap>()
        if (snapshot.device !is QueryOutcome.Present) {
            gaps += gap(candidate, observedAt, "capture:device_${failureName(snapshot.device)}", true)
        }
        if (!uidSuccess) {
            gaps += gap(candidate, observedAt, "capture:uid_${failureName(snapshot.uid)}", true)
        }
        if (emptyBackfill) {
            gaps += gap(candidate, observedAt, "capture:backfill_empty_coverage_not_proven", false)
        }
        if (conflict && isFinalAttempt) {
            gaps += gap(candidate, observedAt, "capture:conflict_retry_exhausted", false)
        }
        val errors = buildList {
            describe("device", snapshot.device)?.let(::add)
            describe("uid", snapshot.uid)?.let(::add)
            if (conflict) add("uid total exceeds device after bounded retry")
            if (emptyBackfill) add("empty system report does not prove retained backfill coverage")
        }.joinToString("; ").take(1024).ifBlank { null }
        return CellSubmission(
            ledgerId = meta.ledgerId,
            recordClass = candidate.recordClass,
            key = candidate.key,
            ledgerDay = candidate.ledgerDay,
            observedAtUtc = observedAt,
            trigger = request.trigger,
            durationMs = snapshot.totalElapsedMs.coerceAtLeast(0L),
            sourceStatus = source,
            coverageStatus = coverage,
            deviceBytes = deviceBytes,
            components = components,
            attributions = attributions,
            errorSummary = errors,
            gaps = gaps,
            attemptId = attemptId(request.runId, candidate.key.storageKey, snapshot.query.transport, attempt),
            observedWindow = candidate.observedWindow(),
        )
    }

    private fun deniedSubmission(
        candidate: CaptureCandidate,
        transport: Transport,
        observedAt: Instant,
        request: HarvestRequest,
        attempt: Int,
    ) = CellSubmission(
        ledgerId = meta.ledgerId,
        recordClass = candidate.recordClass,
        key = candidate.key.copy(transport = transport),
        ledgerDay = candidate.ledgerDay,
        observedAtUtc = observedAt,
        trigger = request.trigger,
        durationMs = 0L,
        sourceStatus = SourceStatus.DENIED,
        coverageStatus = CoverageStatus.KNOWN_UNCOVERED,
        deviceBytes = null,
        components = null,
        attributions = emptyList(),
        errorSummary = "Usage Access is not granted; no query was issued",
        gaps = listOf(
            CoverageGap(
                gapId = gapId(candidate.key.copy(transport = transport), "capture:permission_denied"),
                ledgerId = meta.ledgerId,
                startUtc = candidate.queryStartUtc,
                endUtcExclusive = candidate.queryEndUtcExclusive,
                transport = transport,
                reason = "capture:permission_denied",
                mayBeRecoveredBySystem = true,
                observedAtUtc = observedAt,
            ),
        ),
        attemptId = attemptId(request.runId, candidate.key.storageKey, transport, attempt),
        observedWindow = candidate.observedWindow(),
    )

    private fun CaptureCandidate.observedWindow(): ObservedWindow =
        if (recordClass == RecordClass.PROVISIONAL) {
            ObservedWindow.open(key, queryStartUtc, queryEndUtcExclusive)
        } else {
            ObservedWindow.tracking(key, queryStartUtc)
        }

    private suspend fun clockRegression(
        request: HarvestRequest,
        started: Instant,
        previousWall: Instant?,
    ): HarvestReport {
        val localDate = started.atZone(meta.zoneId).toLocalDate()
        val (start, end) = hourWindows(localDate, meta.zoneId).first { (start, end) ->
            !started.isBefore(start) && started.isBefore(end)
        }
        val counters = MutableCounters()
        Transport.entries.forEachIndexed { index, transport ->
            val key = dev.trafficlight.ledger.model.CellKey(meta.ledgerId, Grain.HOUR, start, end, transport)
            val observed = Instant.ofEpochMilli(started.toEpochMilli()).plusMillis(index.toLong())
            val submission = CellSubmission(
                ledgerId = meta.ledgerId,
                recordClass = RecordClass.PROVISIONAL,
                key = key,
                ledgerDay = localDate,
                observedAtUtc = observed,
                trigger = request.trigger,
                durationMs = 0L,
                sourceStatus = SourceStatus.ERROR,
                coverageStatus = CoverageStatus.UNKNOWN,
                deviceBytes = null,
                components = null,
                attributions = emptyList(),
                errorSummary = "wall clock moved backward; capture deferred without rewriting history",
                gaps = listOf(
                    CoverageGap(
                        gapId = gapId(key, "capture:wall_clock_regression"),
                        ledgerId = meta.ledgerId,
                        startUtc = start,
                        endUtcExclusive = end,
                        transport = transport,
                        reason = "capture:wall_clock_regression",
                        mayBeRecoveredBySystem = true,
                        observedAtUtc = observed,
                    ),
                ),
                attemptId = attemptId(request.runId, key.storageKey, transport, 1),
            )
            val commit = writeStore.submit(submission)
            count(commit, counters)
            counters.observations += 1
            counters.gapsSubmitted += 1
            appendQuietly(
                HarvestObservationEvent(
                    request.runId, clock.instant(), key.storageKey, transport.name, 1,
                    SourceStatus.ERROR.name, Consistency.NOT_ASSESSABLE.name, false, 0, 0L, commit.label(), false,
                ),
            )
        }
        val completed = clock.instant()
        val report = HarvestReport(
            runId = request.runId,
            trigger = request.trigger,
            outcome = HarvestOutcome.CLOCK_REGRESSION,
            accessGranted = false,
            plannedCells = 0,
            observations = counters.observations,
            committed = counters.committed,
            canonicalInserted = counters.inserted,
            canonicalReplaced = counters.replaced,
            provisionalUpdated = counters.provisional,
            idempotent = counters.idempotent,
            conflictsQueued = counters.conflicts,
            attemptsOnly = counters.attemptOnly,
            gapsSubmitted = counters.gapsSubmitted,
            failedCells = 0,
            startedAtUtc = started,
            completedAtUtc = completed,
            latencyMs = (completed.toEpochMilli() - started.toEpochMilli()).coerceAtLeast(0L),
            enqueueLatencyMs = enqueueLatency(request.enqueuedAtUtc, started),
            detail = "wall clock $started is before previous observation ${previousWall ?: meta.enabledAtUtc}",
        )
        appendResult(report)
        return report
    }

    private suspend fun appendResult(report: HarvestReport) {
        appendQuietly(
            HarvestResultEvent(
                runId = report.runId,
                occurredAtUtc = report.completedAtUtc,
                trigger = report.trigger,
                outcome = report.outcome.name,
                accessGranted = report.accessGranted,
                plannedCells = report.plannedCells,
                observations = report.observations,
                committed = report.committed,
                idempotent = report.idempotent,
                conflicts = report.conflictsQueued,
                attemptOnly = report.attemptsOnly,
                latencyMs = report.latencyMs,
                enqueueLatencyMs = report.enqueueLatencyMs,
                detail = report.detail,
            ),
        )
    }

    private suspend fun appendQuietly(event: HarvestJournalEvent) {
        try {
            journal.append(event)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Throwable) {
            // Journal diagnostics are best-effort and must not erase a durable
            // ledger submission or crash a background worker.
        }
    }

    private fun shouldRetry(submission: CellSubmission): Boolean =
        submission.sourceStatus != SourceStatus.OK && submission.sourceStatus != SourceStatus.DENIED

    private fun gap(candidate: CaptureCandidate, observedAt: Instant, reason: String, recoverable: Boolean) = CoverageGap(
        gapId = gapId(candidate.key, reason),
        ledgerId = meta.ledgerId,
        startUtc = candidate.queryStartUtc,
        endUtcExclusive = candidate.queryEndUtcExclusive,
        transport = candidate.key.transport,
        reason = reason,
        mayBeRecoveredBySystem = recoverable,
        observedAtUtc = observedAt,
    )

    private fun gapId(key: dev.trafficlight.ledger.model.CellKey, reason: String): GapId =
        GapId("gap-${sha256("${key.ledgerId.value}|${key.startUtc}|${key.endUtcExclusive}|${key.transport}|$reason").take(36)}")

    private fun attemptId(runId: String, cell: String, transport: Transport, attempt: Int): String =
        "attempt-${sha256("$runId|$cell|$transport|$attempt").take(48)}"

    private fun enqueueLatency(enqueued: Instant?, started: Instant): Long? =
        enqueued?.let { (started.toEpochMilli() - it.toEpochMilli()).coerceAtLeast(0L) }

    private fun failedInventory(observedAt: Instant, reason: String) = ResolvedInventory(
        observation = AppInventoryObservation(
            observedAtUtc = observedAt,
            currentAndroidUser = 0,
            apps = emptyList(),
            scanSucceeded = false,
            error = reason,
            ownerLookupFailures = 0,
        ),
        ownership = emptyMap(),
        identitiesRecorded = 0,
        epochsRecorded = 0,
        epochsRotated = 0,
        sharedUids = emptySet(),
    )

    private fun describe(label: String, outcome: QueryOutcome<*>): String? = when (outcome) {
        is QueryOutcome.Present -> null
        QueryOutcome.Denied -> "$label query denied by platform"
        is QueryOutcome.Error -> "$label query failed: ${outcome.reason}"
    }

    private fun failureName(outcome: QueryOutcome<*>): String = when (outcome) {
        is QueryOutcome.Present -> "ok"
        QueryOutcome.Denied -> "denied"
        is QueryOutcome.Error -> if (outcome.partial != null) "partial_error" else "error"
    }

    private fun Boolean?.orFalse(): Boolean = this ?: false

    private fun Throwable.describe(): String = "${javaClass.simpleName}: ${message.orEmpty().take(240)}"

    private fun CommitResult.label(): String = when (this) {
        is CommitResult.CanonicalInserted -> "inserted:${recordClass}"
        is CommitResult.CanonicalReplaced -> "replaced"
        is CommitResult.ProvisionalUpdated -> "provisional-updated"
        is CommitResult.Idempotent -> "idempotent"
        is CommitResult.ConflictQueued -> "conflict:${reason}"
        is CommitResult.AttemptOnly -> "attempt-only"
    }

    private fun count(result: CommitResult, counters: MutableCounters) {
        when (result) {
            is CommitResult.CanonicalInserted -> {
                counters.committed += 1
                if (result.recordClass == RecordClass.ACCEPTED) counters.inserted += 1
                else counters.provisional += 1
            }
            is CommitResult.CanonicalReplaced -> {
                counters.committed += 1
                counters.replaced += 1
            }
            is CommitResult.ProvisionalUpdated -> {
                counters.committed += 1
                counters.provisional += 1
            }
            is CommitResult.Idempotent -> counters.idempotent += 1
            is CommitResult.ConflictQueued -> {
                counters.committed += 1
                counters.conflicts += 1
            }
            is CommitResult.AttemptOnly -> counters.attemptOnly += 1
        }
    }

    private data class MutableCounters(
        var observations: Int = 0,
        var committed: Int = 0,
        var inserted: Int = 0,
        var replaced: Int = 0,
        var provisional: Int = 0,
        var idempotent: Int = 0,
        var conflicts: Int = 0,
        var attemptOnly: Int = 0,
        var gapsSubmitted: Int = 0,
        var failedCells: Int = 0,
    )

    companion object {
        private val processMutexes = ConcurrentHashMap<String, Mutex>()
        private fun mutexFor(ledgerId: LedgerId): Mutex = processMutexes.getOrPut(ledgerId.value) { Mutex() }
    }
}

class ForegroundRefresh internal constructor(private val coordinator: HarvestCoordinator) {
    suspend fun refresh(enqueuedAtUtc: Instant? = null): HarvestReport {
        val report = coordinator.harvest(
            HarvestRequest(trigger = Trigger.FOREGROUND, enqueuedAtUtc = enqueuedAtUtc),
        )
        HarvestCompletionHooks.notifyCompleted(report)
        return report
    }
}

class NextDueCells internal constructor(
    private val meta: LedgerMeta,
    private val policy: CapturePolicy,
    private val store: LedgerReadStore,
) {
    suspend fun read(nowUtc: Instant): CapturePlan = CapturePlanner(meta, policy).plan(nowUtc, store)
}
