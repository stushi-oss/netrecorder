package dev.trafficlight.ledger.model

import java.math.BigInteger
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReconciliationAndQualityTest {
    @Test
    fun `successful empty reports are known zero while absent evidence stays null`() {
        val knownZero = Reconciler.reconcile(RawBytes.ZERO, emptyList())
        val noEvidence = Reconciler.reconcile(null, null)
        val deviceOnly = Reconciler.reconcile(RawBytes(8, 2), null)
        val componentsOnly = Reconciler.reconcile(null, listOf(RawComponent(10_001, RawBytes(8, 2))))

        assertEquals(Consistency.MATCHED, knownZero.consistency)
        assertEquals(BigBytes.ZERO, knownZero.difference)
        assertEquals(Consistency.NOT_ASSESSABLE, noEvidence.consistency)
        assertNull(noEvidence.deviceTotal)
        assertNull(noEvidence.componentTotal)
        assertNull(deviceOnly.difference)
        assertNull(componentsOnly.deviceTotal)
        assertEquals(BigBytes(BigInteger.valueOf(8), BigInteger.valueOf(2)), componentsOnly.componentTotal)
    }

    @Test
    fun `signed reconciliation keeps positive residual and negative conflict unclamped`() {
        val positive = Reconciler.reconcile(
            RawBytes(100, 50),
            listOf(RawComponent(10_001, RawBytes(60, 40)), RawComponent(-5, RawBytes(5, 5))),
        )
        val conflict = Reconciler.reconcile(
            RawBytes(100, 50),
            listOf(RawComponent(10_001, RawBytes(110, 60))),
        )

        assertEquals(Consistency.DEVICE_GREATER, positive.consistency)
        assertEquals(BigBytes(BigInteger.valueOf(35), BigInteger.valueOf(5)), positive.difference)
        assertEquals(Consistency.UID_GREATER_CONFLICT, conflict.consistency)
        assertEquals(BigBytes(BigInteger.valueOf(-10), BigInteger.valueOf(-10)), conflict.difference)
        assertEquals(RawBytes(100, 50), RawBytes(100, 50))
    }

    @Test
    fun `arbitrary precision sums do not overflow`() {
        val nearMax = RawBytes(Long.MAX_VALUE - 1, Long.MAX_VALUE)
        val result = Reconciler.reconcile(RawBytes(Long.MAX_VALUE, Long.MAX_VALUE), listOf(RawComponent(1, nearMax), RawComponent(2, nearMax)))

        assertEquals(Consistency.UID_GREATER_CONFLICT, result.consistency)
        assertEquals(BigInteger.valueOf(Long.MAX_VALUE).subtract(BigInteger.TWO), result.difference!!.txBytes.abs())
        assertTrue(result.componentTotal!!.totalBytes > BigInteger.valueOf(Long.MAX_VALUE))
    }

    @Test
    fun `quality axes stay independent and gaps prevent closed ranking`() {
        val matched = submission(LocalDate.of(2026, 1, 5), RawBytes.ZERO, emptyList()).accepted("zero")
        val residual = submission(LocalDate.of(2026, 1, 6), RawBytes(20, 0), listOf(RawComponent(-5, RawBytes(5, 0))))
            .accepted("residual")
        val conflict = submission(LocalDate.of(2026, 1, 7), RawBytes(5, 0), listOf(RawComponent(10_001, RawBytes(7, 0))))
            .copy(attributions = listOf(AttributionResolution.unmapped(10_001))).accepted("conflict")

        assertEquals(SourceStatus.OK, aggregateQuality(listOf(matched, residual), 0, false).sourceStatus)
        assertEquals(Consistency.DEVICE_GREATER, aggregateQuality(listOf(matched, residual), 0, false).consistency)
        assertTrue(aggregateQuality(listOf(matched, residual), 0, false).rankingClosed)
        assertFalse(aggregateQuality(listOf(matched, residual), 1, false).rankingClosed)
        assertEquals(Consistency.UID_GREATER_CONFLICT, aggregateQuality(listOf(residual, conflict), 0, false).consistency)
        assertEquals(SourceStatus.PARTIAL, aggregateQuality(listOf(matched.copy(sourceStatus = SourceStatus.PARTIAL)), 0, true).sourceStatus)
        assertEquals(DataQuality.UNKNOWN, aggregateQuality(emptyList(), 0, false))
    }

    @Test
    fun `denied and error candidates retain no invented amounts`() {
        val denied = submission(LocalDate.of(2026, 1, 5), null, null, source = SourceStatus.DENIED, coverage = CoverageStatus.UNKNOWN)
        val failed = submission(LocalDate.of(2026, 1, 5), null, null, source = SourceStatus.ERROR, coverage = CoverageStatus.KNOWN_UNCOVERED, errorSummary = "platform failure")

        assertFalse(denied.hasMonetaryEvidence)
        assertFalse(failed.hasMonetaryEvidence)
        assertNull(denied.reconciliation.deviceTotal)
        assertNull(failed.reconciliation.componentTotal)
        assertTrue(runCatching {
            submission(LocalDate.of(2026, 1, 5), RawBytes.ZERO, emptyList(), source = SourceStatus.DENIED)
        }.isFailure)
    }
}
