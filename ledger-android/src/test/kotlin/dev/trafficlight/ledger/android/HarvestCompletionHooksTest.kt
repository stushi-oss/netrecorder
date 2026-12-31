package dev.trafficlight.ledger.android

import dev.trafficlight.ledger.model.Trigger
import java.time.Instant
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test

class HarvestCompletionHooksTest {
    @After fun tearDown() = HarvestCompletionHooks.clearForTests()

    @Test
    fun `duplicate completion notification for one run publishes callback once and a new run once`() = runBlocking {
        val callbacks = mutableListOf<String>()
        HarvestCompletionHooks.install { report -> callbacks += report.runId }
        val first = report("run-1")
        HarvestCompletionHooks.notifyCompleted(first)
        HarvestCompletionHooks.notifyCompleted(first)
        assertEquals(listOf("run-1"), callbacks)

        val second = report("run-2")
        HarvestCompletionHooks.notifyCompleted(second)
        HarvestCompletionHooks.notifyCompleted(second)
        assertEquals(listOf("run-1", "run-2"), callbacks)
    }

    private fun report(runId: String) = HarvestReport(
        runId = runId,
        trigger = Trigger.WORKER,
        outcome = HarvestOutcome.COMPLETE,
        accessGranted = true,
        plannedCells = 2,
        observations = 2,
        committed = 2,
        canonicalInserted = 2,
        canonicalReplaced = 0,
        provisionalUpdated = 0,
        idempotent = 0,
        conflictsQueued = 0,
        attemptsOnly = 0,
        gapsSubmitted = 0,
        failedCells = 0,
        startedAtUtc = Instant.parse("2026-12-31T01:00:00Z"),
        completedAtUtc = Instant.parse("2026-12-31T01:00:01Z"),
        latencyMs = 1_000,
        enqueueLatencyMs = null,
    )
}
