package dev.trafficlight.app.widget

import dev.trafficlight.ledger.model.WidgetRefreshAttempt
import dev.trafficlight.ledger.model.WidgetRefreshOutcome
import dev.trafficlight.ledger.model.WidgetSnapshot
import dev.trafficlight.ledger.model.WidgetUsageSnapshot
import java.time.Instant
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class WidgetSnapshotStoreTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test
    fun `generation is persistent monotonic and stale completion cannot replace newer snapshot`() = runTest {
        val first = WidgetSnapshotStore(temporary.root)
        val generation1 = first.claimGeneration()
        val generation2 = first.claimGeneration()
        assertEquals(1L, generation1)
        assertEquals(2L, generation2)
        val newer = WidgetSnapshot.unknown(2, Instant.parse("2026-12-31T01:00:00Z"), false, null)
        assertTrue(first.publishIfNewer(newer))

        // A new instance simulates a later process/worker. Generation survives.
        val restarted = WidgetSnapshotStore(temporary.root)
        assertEquals(3L, restarted.claimGeneration())
        val olderCompletion = WidgetSnapshot.unknown(1, Instant.parse("2026-12-31T02:00:00Z"), false, null)
        assertFalse(restarted.publishIfNewer(olderCompletion))
        assertEquals(newer, restarted.read())
        val newerCompletion = WidgetSnapshot.unknown(3, Instant.parse("2026-12-31T03:00:00Z"), false, null)
        assertTrue(restarted.publishIfNewer(newerCompletion))
        assertEquals(3L, restarted.read()!!.generation)
    }

    @Test
    fun `concurrent claims are unique and no temporary file remains after atomic rename`() = runTest {
        val store = WidgetSnapshotStore(temporary.root)
        val claims = (1..24).map { async { store.claimGeneration() } }.awaitAll()
        assertEquals((1L..24L).toList(), claims.sorted())
        assertTrue(store.publishIfNewer(WidgetSnapshot.unknown(24, Instant.EPOCH, true, null)))
        assertTrue(temporary.root.listFiles()!!.none { it.name.endsWith(".tmp") })
        assertTrue(temporary.root.listFiles()!!.any { it.name == "widget-snapshot.v1" })
    }

    @Test
    fun `corrupt or future schema is rejected whole and does not become unknown data`() = runTest {
        val store = WidgetSnapshotStore(temporary.root)
        store.publishIfNewer(WidgetSnapshot.unknown(1, Instant.EPOCH, false, null))
        val target = temporary.root.resolve("widget-snapshot.v1")
        target.writeText(target.readText().replace("schema=1", "schema=99"))
        assertNull(store.read())
        target.writeText("{")
        assertNull(store.read())
    }

    @Test
    fun `redraw gate coalesces only within the configured window`() = runTest {
        val store = WidgetSnapshotStore(temporary.root)
        assertTrue(store.tryClaimRefresh(10_000L, 5_000L))
        assertFalse(store.tryClaimRefresh(14_999L, 5_000L))
        assertTrue(store.tryClaimRefresh(15_000L, 5_000L))
        // Clock moving backwards must not permanently suppress refresh.
        assertTrue(store.tryClaimRefresh(14_000L, 5_000L))
    }
}
