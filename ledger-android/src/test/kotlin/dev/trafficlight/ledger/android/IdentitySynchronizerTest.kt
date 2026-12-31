package dev.trafficlight.ledger.android

import dev.trafficlight.ledger.model.AppIdentity
import dev.trafficlight.ledger.model.AttributionKind
import dev.trafficlight.ledger.model.AttributionStatus
import dev.trafficlight.ledger.model.EpochId
import dev.trafficlight.ledger.model.InstallationEpoch
import dev.trafficlight.ledger.model.PresentationSnapshot
import dev.trafficlight.ledger.model.SubjectId
import java.time.Instant
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class IdentitySynchronizerTest {
    private val now = Instant.parse("2026-02-01T12:00:00Z")

    @Test
    fun `unique visible package gets an epoch and observation-time presentation`() = runBlocking {
        val directory = FakeDirectory()
        val resolved = IdentitySynchronizer(directory).synchronize(inventory(app("com.example.alpha", 10_001, Instant.parse("2026-01-01T00:00:00Z"))))

        assertEquals(1, resolved.identitiesRecorded)
        assertEquals(1, resolved.epochsRecorded)
        assertEquals(10_001, directory.epochs.single().rawUid)
        assertEquals("Alpha", directory.snapshots.single().label)
        assertTrue(directory.snapshots.single().iconKey.orEmpty().startsWith("pending-icon-content:"))
        val resolver = WindowAttributionResolver(resolved)
        val result = resolver.resolve(10_001, Instant.parse("2026-01-31T00:00:00Z"), now)
        assertEquals(AttributionKind.APP, result.kind)
        assertEquals(AttributionStatus.RESOLVED, result.status)
    }

    @Test
    fun `shared or visibility-incomplete UID never creates exclusive ownership`() = runBlocking {
        val shared = app("com.example.one", 10_002, now.minusSeconds(10_000)).copy(
            platformPackagesForUid = listOf("com.example.one", "com.example.hiddenOrSecond"),
        )
        val second = app("com.example.two", 10_002, now.minusSeconds(10_000)).copy(
            platformPackagesForUid = listOf("com.example.one", "com.example.hiddenOrSecond"),
        )
        val directory = FakeDirectory()
        val resolved = IdentitySynchronizer(directory).synchronize(inventory(shared, second))
        assertTrue(directory.epochs.isEmpty())
        assertTrue(10_002 in resolved.sharedUids)
        val attribution = WindowAttributionResolver(resolved).resolve(10_002, now.minusSeconds(3600), now)
        assertEquals(AttributionStatus.SHARED_UID, attribution.status)

        val incomplete = app("com.example.visibleOnly", 10_003, now.minusSeconds(10_000)).copy(platformPackagesForUid = emptyList())
        val incompleteResolved = IdentitySynchronizer(FakeDirectory()).synchronize(inventory(incomplete))
        assertTrue(incompleteResolved.ownership.isEmpty())
        assertEquals(
            AttributionStatus.AMBIGUOUS_MAPPING,
            WindowAttributionResolver(incompleteResolved).resolve(10_003, now.minusSeconds(3600), now).status,
        )
    }

    @Test
    fun `reused UID closes prior epoch and does not backdate new package`() = runBlocking {
        val oldSubject = IdentitySynchronizer.subjectId(0, "com.example.old")
        val directory = FakeDirectory().apply {
            epochs += InstallationEpoch(
                epochId = EpochId("old"),
                subjectId = oldSubject,
                androidUserId = 0,
                rawUid = 10_004,
                validFromUtc = Instant.parse("2025-01-01T00:00:00Z"),
                validUntilUtcExclusive = null,
                mappingRevision = 1,
            )
        }
        val newPackage = app("com.example.new", 10_004, Instant.parse("2026-01-15T00:00:00Z"))
        val resolved = IdentitySynchronizer(directory).synchronize(inventory(newPackage))

        assertEquals(1, resolved.epochsRotated)
        val old = directory.epochs.first { it.epochId == EpochId("old") }
        assertEquals(Instant.parse("2026-01-15T00:00:00Z"), old.validUntilUtcExclusive)
        val current = resolved.ownership.getValue(10_004)
        assertEquals(Instant.parse("2026-01-15T00:00:00Z"), current.validFromUtc)
        val resolver = WindowAttributionResolver(resolved)
        assertEquals(
            AttributionStatus.AMBIGUOUS_MAPPING,
            resolver.resolve(10_004, Instant.parse("2025-12-01T00:00:00Z"), Instant.parse("2025-12-02T00:00:00Z")).status,
        )
        assertEquals(AttributionKind.APP, resolver.resolve(10_004, Instant.parse("2026-01-20T00:00:00Z"), now).kind)
    }

    @Test
    fun `negative hotspot and other-user positive UID are classified without guessing packages`() {
        val resolved = IdentitySynchronizer(FakeDirectory()).let { synchronizer ->
            runBlocking { synchronizer.synchronize(inventory()) }
        }
        val resolver = WindowAttributionResolver(resolved)
        assertEquals(AttributionKind.HOTSPOT, resolver.resolve(-5, now.minusSeconds(10), now).kind)
        assertEquals(AttributionKind.SYSTEM_OR_SPECIAL, resolver.resolve(1000, now.minusSeconds(10), now).kind)
        assertEquals(AttributionKind.OTHER_USER, resolver.resolve(110_001, now.minusSeconds(10), now).kind)
        assertNull(resolver.resolve(10_999, now.minusSeconds(10), now).subjectId)
        assertFalse(resolver.resolve(10_999, now.minusSeconds(10), now).kind == AttributionKind.APP)
    }

    private fun inventory(vararg apps: VisibleApp) = AppInventoryObservation(
        observedAtUtc = now,
        currentAndroidUser = 0,
        apps = apps.toList(),
        scanSucceeded = true,
        error = null,
        ownerLookupFailures = 0,
    )

    private fun app(packageName: String, uid: Int, installed: Instant) = VisibleApp(
        androidUserId = 0,
        packageName = packageName,
        uid = uid,
        label = if (packageName.endsWith("alpha")) "Alpha" else packageName,
        iconKey = "pending-icon-content:test",
        versionName = "1.0",
        firstInstallUtc = installed,
        lastUpdateUtc = installed,
        platformPackagesForUid = listOf(packageName),
    )

    private class FakeDirectory : InstallationDirectory {
        val epochs = mutableListOf<InstallationEpoch>()
        val snapshots = mutableListOf<PresentationSnapshot>()
        val identities = mutableListOf<AppIdentity>()

        override suspend fun epochsForUid(rawUid: Int) = epochs.filter { it.rawUid == rawUid }
        override suspend fun recordIdentity(identity: AppIdentity) {
            if (identities.none { it.subjectId == identity.subjectId }) identities += identity
        }
        override suspend fun recordEpoch(epoch: InstallationEpoch) {
            epochs += epoch
        }
        override suspend fun rotateEpoch(previousEpochId: EpochId, replacement: InstallationEpoch) {
            val index = epochs.indexOfFirst { it.epochId == previousEpochId }
            val previous = epochs[index]
            epochs[index] = previous.copy(validUntilUtcExclusive = replacement.validFromUtc)
            epochs += replacement
        }
        override suspend fun recordPresentation(snapshot: PresentationSnapshot) {
            if (snapshots.none { it.snapshotId == snapshot.snapshotId }) snapshots += snapshot
        }
    }
}
