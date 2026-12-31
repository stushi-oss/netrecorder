package dev.trafficlight.ledger.android

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.work.WorkManager
import androidx.work.testing.WorkManagerTestInitHelper
import dev.trafficlight.ledger.model.Trigger
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class HarvestSchedulerTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private val now = Instant.parse("2026-01-02T03:04:05Z")

    @Before
    fun setUp() {
        WorkManagerTestInitHelper.initializeTestWorkManager(context)
    }

    @Test
    fun `periodic request has one unique name and carries worker input`() = runBlocking {
        val journal = MemoryHarvestJournal()
        val scheduler = HarvestScheduler(context, journal, Clock.fixed(now, ZoneOffset.UTC))
        val launch = scheduler.schedulePeriodic(15)
        assertNotNull(scheduler.periodicSummary())
        assertTrue(scheduler.periodicSummary()!!.state in setOf("ENQUEUED", "RUNNING"))
        assertTrue(journal.recorded.single() is HarvestEnqueuedEvent)
        val enqueued = journal.recorded.single() as HarvestEnqueuedEvent
        assertEquals(Trigger.WORKER, enqueued.trigger)
        assertTrue(enqueued.periodic)

        val input = HarvestScheduler.workerInput(launch.runId, Trigger.WORKER, now, periodic = true)
        assertEquals(launch.runId, input.getString(HarvestScheduler.KEY_RUN_ID))
        assertEquals(Trigger.WORKER.name, input.getString(HarvestScheduler.KEY_TRIGGER))
        assertEquals(now.toEpochMilli(), input.getLong(HarvestScheduler.KEY_ENQUEUED_AT_UTC_MS, -1))
        assertTrue(input.getBoolean(HarvestScheduler.KEY_PERIODIC, false))
        assertEquals(1, WorkManager.getInstance(context).getWorkInfosForUniqueWork(HarvestScheduler.UNIQUE_PERIODIC_WORK).get().size)
    }

    @Test
    fun `explicit worker launch records enqueue and uses stable unique work`() = runBlocking {
        val journal = MemoryHarvestJournal()
        val scheduler = HarvestScheduler(context, journal, Clock.fixed(now, ZoneOffset.UTC))
        val launch = scheduler.enqueueWorker("unit-test")
        assertEquals(Trigger.WORKER, launch.trigger)
        val summary = scheduler.oneShotSummary(launch.runId)
        assertNotNull(summary)
        assertEquals("ledger-harvest-${launch.runId}", summary!!.uniqueName)
        val event = journal.recorded.single() as HarvestEnqueuedEvent
        assertEquals("unit-test", event.source)
        assertEquals(now, event.occurredAtUtc)
    }

    @Test
    fun `widget requests coalesce into the one existing HarvestWorker scheduler`() = runBlocking {
        val journal = MemoryHarvestJournal()
        val scheduler = HarvestScheduler(context, journal, Clock.fixed(now, ZoneOffset.UTC))
        val first = scheduler.enqueueWidgetRefresh()
        val second = scheduler.enqueueWidgetRefresh()
        assertEquals(Trigger.WIDGET, first.trigger)
        assertEquals(Trigger.WIDGET, second.trigger)
        assertEquals(2, journal.recorded.filterIsInstance<HarvestEnqueuedEvent>().size)
        val queued = WorkManager.getInstance(context)
            .getWorkInfosForUniqueWork(HarvestScheduler.UNIQUE_WIDGET_REFRESH_WORK).get()
        assertEquals(1, queued.size)
        assertTrue(queued.single().state.name in setOf("ENQUEUED", "RUNNING"))
    }

    @Test(expected = IllegalArgumentException::class)
    fun `production policy rejects unsupported periodic interval`() {
        CapturePolicy(periodicIntervalMinutes = 17)
    }
}
