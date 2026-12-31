package dev.trafficlight.ledger.model

import java.math.BigInteger
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WidgetSnapshotTest {
    private val date = LocalDate.of(2026, 3, 2)
    private val now = Instant.parse("2026-03-02T12:00:00Z")
    private val enabled = Instant.parse("2026-03-02T10:00:00Z")
    private val meta = testMeta().copy(enabledAtUtc = enabled)

    @Test
    fun `accepted plus provisional keeps both semantics and first partial evidence`() = runTest {
        val store = InMemoryLedgerReadStore(meta)
        val acceptedBase = submission(date, RawBytes(100, 0), emptyList(), transport = Transport.CELLULAR)
        store.putAccepted(acceptedBase.copy(observedWindow = ObservedWindow.tracking(acceptedBase.key, enabled)).accepted("accepted"))
        val zeroWifi = submission(date, RawBytes.ZERO, emptyList(), transport = Transport.WIFI)
        store.putAccepted(zeroWifi.accepted("wifi-zero"))
        val open = submission(date, RawBytes(20, 0), emptyList(), transport = Transport.WIFI, recordClass = RecordClass.PROVISIONAL)
        store.putProvisional(open.copy(observedWindow = ObservedWindow.open(open.key, enabled, now)).provisional("open"))

        val snapshot = WidgetSnapshotFactory.build(
            meta = meta,
            store = store,
            nowUtc = now,
            accessPaused = false,
            generation = 7,
            previous = null,
            attempt = WidgetRefreshAttempt(WidgetRefreshOutcome.SUCCESS, now),
            markSuccess = true,
        )

        assertEquals(7, snapshot.generation)
        assertEquals(BigInteger.valueOf(100), snapshot.cellular.acceptedBytes!!.totalBytes)
        assertNull(snapshot.cellular.provisionalBytes)
        assertEquals(BigBytes.ZERO, snapshot.wifi.acceptedBytes)
        assertEquals(BigInteger.valueOf(20), snapshot.wifi.provisionalBytes!!.totalBytes)
        assertTrue(snapshot.firstPartial)
        assertEquals(now, snapshot.lastSuccessAtUtc)
        assertEquals(WidgetRefreshOutcome.SUCCESS, snapshot.latestAttempt!!.outcome)
    }

    @Test
    fun `only provisional is observed but never becomes accepted`() = runTest {
        val store = InMemoryLedgerReadStore(meta.copy(enabledAtUtc = Instant.parse("2026-03-01T00:00:00Z")))
        val open = submission(date, RawBytes(20, 0), emptyList(), transport = Transport.WIFI, recordClass = RecordClass.PROVISIONAL)
        store.putProvisional(open.copy(observedWindow = ObservedWindow.open(open.key, date.atStartOfDay(ZoneOffset.UTC).toInstant().plusSeconds(3600), now)).provisional("open"))

        val snapshot = WidgetSnapshotFactory.build(
            meta = store.ledgerMeta(UTC_LEDGER),
            store = store,
            nowUtc = now,
            accessPaused = false,
            generation = 3,
            previous = null,
            markSuccess = false,
        )

        assertNull(snapshot.cellular.acceptedBytes)
        assertNull(snapshot.cellular.provisionalBytes)
        assertEquals(WidgetQuality.UNKNOWN, snapshot.cellular.quality)
        assertNull(snapshot.wifi.acceptedBytes)
        assertEquals(BigInteger.valueOf(20), snapshot.wifi.provisionalBytes!!.totalBytes)
        assertTrue(snapshot.wifi.quality.hasProvisionalValue)
        assertFalse(
            "enabled=${store.ledgerMeta(UTC_LEDGER)!!.enabledAtUtc} generatedDay=${snapshot.ledgerDay} firstPartial=${snapshot.firstPartial}",
            snapshot.firstPartial,
        )
        assertNull(snapshot.lastSuccessAtUtc)
    }

    @Test
    fun `partial conflict and gap keep real device bytes without clamping or closing`() = runTest {
        val store = InMemoryLedgerReadStore(meta)
        val conflict = submission(
            date,
            device = RawBytes(100, 0),
            components = listOf(RawComponent(10_001, RawBytes(150, 0))),
            transport = Transport.CELLULAR,
            source = SourceStatus.PARTIAL,
            coverage = CoverageStatus.REPORTED,
        ).accepted("conflict")
        assertEquals(Consistency.UID_GREATER_CONFLICT, conflict.consistency)
        store.putAccepted(conflict)
        store.putAccepted(submission(date, RawBytes.ZERO, emptyList(), transport = Transport.WIFI).accepted("wifi"))
        val start = date.atStartOfDay(ZoneOffset.UTC).toInstant()
        store.addGap(CoverageGap(GapId("gap-wifi"), UTC_LEDGER, start, now, Transport.WIFI, "capture:test", true, now))

        val snapshot = WidgetSnapshotFactory.build(
            meta = meta,
            store = store,
            nowUtc = now,
            accessPaused = false,
            generation = 9,
            previous = null,
            markSuccess = true,
        )

        assertEquals(BigInteger.valueOf(100), snapshot.cellular.acceptedBytes!!.totalBytes)
        assertEquals(SourceStatus.PARTIAL, snapshot.cellular.quality.sourceStatus)
        assertEquals(Consistency.UID_GREATER_CONFLICT, snapshot.cellular.quality.consistency)
        assertEquals(1, snapshot.wifi.quality.gapCount)
        assertEquals(BigBytes.ZERO, snapshot.wifi.acceptedBytes)
    }

    @Test
    fun `unknown has no bytes while explicit zero is known`() = runTest {
        val empty = InMemoryLedgerReadStore(meta)
        val unknown = WidgetSnapshotFactory.build(meta, empty, now, false, 1, null)
        assertNull(unknown.cellular.acceptedBytes)
        assertNull(unknown.totalBytesForTest())
        assertFalse(unknown.hasAnyObservedBytes)

        val zeroStore = InMemoryLedgerReadStore(meta)
        zeroStore.putAccepted(submission(date, RawBytes.ZERO, emptyList(), transport = Transport.CELLULAR).accepted("zero-c"))
        zeroStore.putAccepted(submission(date, RawBytes.ZERO, emptyList(), transport = Transport.WIFI).accepted("zero-w"))
        val zero = WidgetSnapshotFactory.build(meta, zeroStore, now, false, 2, null)
        assertEquals(BigBytes.ZERO, zero.cellular.acceptedBytes)
        assertEquals(BigBytes.ZERO, zero.wifi.acceptedBytes)
        assertEquals(BigInteger.ZERO, zero.totalBytesForTest())
    }

    @Test
    fun `missing ledger or previous error retains no fake data and no last success`() = runTest {
        val previous = WidgetSnapshot(
            generation = 4,
            ledgerId = "ledger-test",
            zoneId = "UTC",
            ledgerDay = date,
            generatedAtUtc = now,
            cellular = WidgetUsageSnapshot(
                BigBytes.of(RawBytes(10, 0)),
                null,
                WidgetQuality(SourceStatus.OK, CoverageStatus.REPORTED, Consistency.MATCHED, 0, false),
            ),
            wifi = WidgetUsageSnapshot.UNKNOWN,
            firstPartial = false,
            accessPaused = false,
            lastSuccessAtUtc = Instant.parse("2026-03-02T11:00:00Z"),
            latestAttempt = WidgetRefreshAttempt(WidgetRefreshOutcome.SUCCESS, now),
        )
        val error = WidgetSnapshotFactory.build(
            meta = meta,
            store = InMemoryLedgerReadStore(meta),
            nowUtc = now.plusSeconds(60),
            accessPaused = false,
            generation = 5,
            previous = previous,
            attempt = WidgetRefreshAttempt(WidgetRefreshOutcome.ERROR, now.plusSeconds(60)),
        )
        assertEquals(previous.lastSuccessAtUtc, error.lastSuccessAtUtc)
        assertEquals(WidgetRefreshOutcome.ERROR, error.latestAttempt!!.outcome)
        assertNull(error.cellular.acceptedBytes)
        val noLedger = WidgetSnapshotFactory.build(null, InMemoryLedgerReadStore(meta), now, true, 6, previous)
        assertNull(noLedger.ledgerId)
        assertNull(noLedger.lastSuccessAtUtc)
        assertFalse(noLedger.hasAnyObservedBytes)
    }

    @Test
    fun `codec round trips arbitrary precision nulls zero and rejects other versions`() {
        val huge = BigInteger("1234567890123456789012345678901234567890")
        val snapshot = WidgetSnapshot(
            generation = 42,
            ledgerId = "ledger|test",
            zoneId = "Asia/Shanghai",
            ledgerDay = date,
            generatedAtUtc = now,
            cellular = WidgetUsageSnapshot(
                BigBytes(huge, BigInteger.ZERO),
                BigBytes.ZERO,
                WidgetQuality(SourceStatus.PARTIAL, CoverageStatus.REPORTED, Consistency.UID_GREATER_CONFLICT, 2, true),
            ),
            wifi = WidgetUsageSnapshot.UNKNOWN,
            firstPartial = true,
            accessPaused = true,
            lastSuccessAtUtc = now.minusSeconds(90),
            latestAttempt = WidgetRefreshAttempt(WidgetRefreshOutcome.DENIED, now),
        )
        val encoded = WidgetSnapshotCodec.encode(snapshot)
        assertEquals(snapshot, WidgetSnapshotCodec.decode(encoded))
        assertNull(WidgetSnapshotCodec.decode(encoded.replace("schema=1", "schema=2")))
        assertNull(WidgetSnapshotCodec.decode(encoded.trimEnd().substringBeforeLast('\n')))
        assertNull(WidgetSnapshotCodec.decode("not a snapshot"))
        assertNotNull(WidgetSnapshotCodec.decode(WidgetSnapshotCodec.encode(WidgetSnapshot.unknown(1, now, true, null))))
    }
}

private fun WidgetSnapshot.totalBytesForTest(): BigInteger? {
    fun BigBytes?.total(): BigInteger? = this?.totalBytes
    val accepted = listOf(cellular.acceptedBytes, wifi.acceptedBytes).filterNotNull()
        .fold(BigInteger.ZERO) { sum, bytes -> sum + bytes.totalBytes }
        .takeIf { cellular.acceptedBytes != null || wifi.acceptedBytes != null }
    val provisional = listOf(cellular.provisionalBytes, wifi.provisionalBytes).filterNotNull()
        .fold(BigInteger.ZERO) { sum, bytes -> sum + bytes.totalBytes }
        .takeIf { cellular.provisionalBytes != null || wifi.provisionalBytes != null }
    return when {
        accepted != null && provisional != null -> accepted + provisional
        else -> accepted ?: provisional
    }
}
