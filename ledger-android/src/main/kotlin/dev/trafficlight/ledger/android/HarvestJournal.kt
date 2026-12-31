package dev.trafficlight.ledger.android

import android.content.Context
import dev.trafficlight.ledger.model.Trigger
import java.io.File
import java.time.Instant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

sealed interface HarvestJournalEvent {
    val runId: String
    val occurredAtUtc: Instant
    fun wireFields(): List<Pair<String, String>>
}

data class HarvestEnqueuedEvent(
    override val runId: String,
    override val occurredAtUtc: Instant,
    val trigger: Trigger,
    val source: String,
    val periodic: Boolean,
) : HarvestJournalEvent {
    override fun wireFields() = listOf(
        "event" to "enqueue",
        "runId" to runId,
        "at" to occurredAtUtc.toString(),
        "trigger" to trigger.name,
        "source" to source,
        "periodic" to periodic.toString(),
    )
}

data class HarvestTriggeredEvent(
    override val runId: String,
    override val occurredAtUtc: Instant,
    val trigger: Trigger,
    val enqueuedAtUtc: Instant?,
    val workerAttempt: Int,
) : HarvestJournalEvent {
    override fun wireFields() = listOf(
        "event" to "trigger",
        "runId" to runId,
        "at" to occurredAtUtc.toString(),
        "trigger" to trigger.name,
        "enqueuedAt" to (enqueuedAtUtc?.toString() ?: "-"),
        "workerAttempt" to workerAttempt.toString(),
    )
}

data class HarvestObservationEvent(
    override val runId: String,
    override val occurredAtUtc: Instant,
    val cell: String,
    val transport: String,
    val attempt: Int,
    val sourceStatus: String,
    val consistency: String,
    val devicePresent: Boolean,
    val componentCount: Int,
    val elapsedMs: Long,
    val commit: String,
    val retryScheduled: Boolean,
) : HarvestJournalEvent {
    override fun wireFields() = listOf(
        "event" to "observation",
        "runId" to runId,
        "at" to occurredAtUtc.toString(),
        "cell" to cell,
        "transport" to transport,
        "attempt" to attempt.toString(),
        "source" to sourceStatus,
        "consistency" to consistency,
        "devicePresent" to devicePresent.toString(),
        "componentCount" to componentCount.toString(),
        "elapsedMs" to elapsedMs.toString(),
        "commit" to commit,
        "retryScheduled" to retryScheduled.toString(),
    )
}

data class HarvestResultEvent(
    override val runId: String,
    override val occurredAtUtc: Instant,
    val trigger: Trigger,
    val outcome: String,
    val accessGranted: Boolean,
    val plannedCells: Int,
    val observations: Int,
    val committed: Int,
    val idempotent: Int,
    val conflicts: Int,
    val attemptOnly: Int,
    val latencyMs: Long,
    val enqueueLatencyMs: Long?,
    val detail: String?,
) : HarvestJournalEvent {
    override fun wireFields() = listOf(
        "event" to "result",
        "runId" to runId,
        "at" to occurredAtUtc.toString(),
        "trigger" to trigger.name,
        "outcome" to outcome,
        "accessGranted" to accessGranted.toString(),
        "plannedCells" to plannedCells.toString(),
        "observations" to observations.toString(),
        "committed" to committed.toString(),
        "idempotent" to idempotent.toString(),
        "conflicts" to conflicts.toString(),
        "attemptOnly" to attemptOnly.toString(),
        "latencyMs" to latencyMs.toString(),
        "enqueueLatencyMs" to (enqueueLatencyMs?.toString() ?: "-"),
        "detail" to (detail ?: "-"),
    )
}

interface HarvestJournal {
    suspend fun append(event: HarvestJournalEvent)
    suspend fun recentRawLines(limit: Int = 50): List<String>
}

class FileHarvestJournal(context: Context) : HarvestJournal {
    private val directory = File(context.applicationContext.filesDir, "capture")
    private val file = File(directory, "harvest-journal.log")
    private val lock = Any()

    override suspend fun append(event: HarvestJournalEvent) = withContext(Dispatchers.IO) {
        synchronized(lock) {
            directory.mkdirs()
            file.appendText(event.wireFields().joinToString("\t") { "${it.first}=${clean(it.second)}" } + "\n")
        }
    }

    override suspend fun recentRawLines(limit: Int): List<String> = withContext(Dispatchers.IO) {
        synchronized(lock) {
            if (!file.exists()) emptyList() else file.readLines().takeLast(limit)
        }
    }

    private fun clean(value: String): String = value.replace('\t', ' ').replace('\n', ' ').replace('\r', ' ')
}

class MemoryHarvestJournal : HarvestJournal {
    private val events = mutableListOf<HarvestJournalEvent>()
    val recorded: List<HarvestJournalEvent> get() = events.toList()

    override suspend fun append(event: HarvestJournalEvent) {
        events += event
    }

    override suspend fun recentRawLines(limit: Int): List<String> =
        events.takeLast(limit).map { event -> event.wireFields().joinToString("\t") { "${it.first}=${it.second}" } }
}

interface HarvestCheckpointStore {
    suspend fun lastWallObservedAt(): Instant?
    suspend fun writeLastWallObservedAt(instant: Instant)
}

class AndroidHarvestCheckpointStore(context: Context) : HarvestCheckpointStore {
    private val preferences = context.applicationContext.getSharedPreferences("traffic_light_capture_state", Context.MODE_PRIVATE)
    private val lock = Any()

    override suspend fun lastWallObservedAt(): Instant? = synchronized(lock) {
        preferences.getLong(KEY_LAST_WALL, Long.MIN_VALUE).takeIf { it != Long.MIN_VALUE }?.let(Instant::ofEpochMilli)
    }

    override suspend fun writeLastWallObservedAt(instant: Instant) = synchronized(lock) {
        preferences.edit().putLong(KEY_LAST_WALL, instant.toEpochMilli()).commit()
        Unit
    }

    companion object {
        private const val KEY_LAST_WALL = "last_wall_observed_ms"
    }
}

class MemoryHarvestCheckpointStore(initial: Instant? = null) : HarvestCheckpointStore {
    var value: Instant? = initial
        private set
    override suspend fun lastWallObservedAt(): Instant? = value
    override suspend fun writeLastWallObservedAt(instant: Instant) {
        value = instant
    }
}
