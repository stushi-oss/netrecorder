package dev.trafficlight.ledger.model

import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PeriodTest {
    @Test
    fun `leap month and year follow the ledger calendar`() {
        val resolver = PeriodResolver(testMeta())
        val now = Instant.parse("2024-03-01T00:00:00Z")
        val month = resolver.resolve(PeriodRequest(RangeKind.MONTH, LocalDate.of(2024, 2, 29), UTC_LEDGER), now)
        val year = resolver.resolve(PeriodRequest(RangeKind.YEAR, LocalDate.of(2024, 2, 29), UTC_LEDGER), now)

        assertEquals(Instant.parse("2024-02-01T00:00:00Z"), month.startUtc)
        assertEquals(Instant.parse("2024-03-01T00:00:00Z"), month.endUtcExclusive)
        assertEquals(Instant.parse("2024-01-01T00:00:00Z"), year.startUtc)
        assertEquals(Instant.parse("2025-01-01T00:00:00Z"), year.endUtcExclusive)
    }

    @Test
    fun `DST days have 23 and 25 elapsed hours with exact half-open boundaries`() {
        val zone = ZoneId.of("America/New_York")
        val meta = testMeta(zone)
        val resolver = PeriodResolver(meta)
        val springNow = Instant.parse("2024-03-10T12:00:00Z")
        val spring = resolver.resolve(PeriodRequest(RangeKind.DAY, LocalDate.of(2024, 3, 10), UTC_LEDGER), springNow)
        val fall = dayWindow(LocalDate.of(2024, 11, 3), zone)

        assertEquals(Duration.ofHours(23), Duration.between(spring.startUtc, spring.endUtcExclusive))
        assertEquals(Duration.ofHours(25), Duration.between(fall.first, fall.second))
        assertEquals(23, hourWindows(LocalDate.of(2024, 3, 10), zone).size)
        assertEquals(25, hourWindows(LocalDate.of(2024, 11, 3), zone).size)
        assertFalse(spring.startUtc == fall.first.minus(Duration.ofHours(1)))
    }

    @Test
    fun `Monday week boundary and previous next cannot enter the future`() {
        val resolver = PeriodResolver(testMeta())
        val now = Instant.parse("2026-01-07T12:00:00Z") // Wednesday
        val current = resolver.resolve(PeriodRequest(RangeKind.WEEK, LocalDate.of(2026, 1, 7), UTC_LEDGER), now)
        val previous = resolver.previous(current, now)!!

        assertEquals(Instant.parse("2026-01-05T00:00:00Z"), current.startUtc)
        assertEquals(Instant.parse("2026-01-12T00:00:00Z"), current.endUtcExclusive)
        assertEquals(Instant.parse("2025-12-29T00:00:00Z"), previous.startUtc)
        assertEquals(current.startUtc, resolver.next(previous, now)!!.startUtc)
        assertNull(resolver.next(current, now))
        assertTrue(current.isCurrent)
        assertTrue(runCatching { resolver.resolve(PeriodRequest(RangeKind.DAY, LocalDate.of(2026, 1, 8), UTC_LEDGER), now) }.isFailure)
    }

    @Test
    fun `current range freezes query at now while retaining natural end`() {
        val zone = ZoneId.of("Asia/Shanghai")
        val resolver = PeriodResolver(testMeta(zone))
        val now = Instant.parse("2026-01-03T05:30:00Z")
        val year = resolver.resolve(PeriodRequest(RangeKind.YEAR, LocalDate.of(2026, 1, 1), UTC_LEDGER), now)

        assertEquals(Instant.parse("2025-12-31T16:00:00Z"), year.startUtc)
        assertEquals(now, year.queryEndUtcExclusive)
        assertTrue(year.endUtcExclusive.isAfter(now))
        assertTrue(year.isCurrent)
    }

    @Test
    fun `ALL starts at backfilled evidence before ledger enable time`() {
        val resolver = PeriodResolver(testMeta())
        val now = Instant.parse("2026-02-02T12:00:00Z")
        val backfill = Instant.parse("2025-10-01T00:00:00Z")
        val all = resolver.resolveAll(now, backfill)

        assertEquals(backfill, all.startUtc)
        assertEquals(now, all.queryEndUtcExclusive)
        assertTrue(all.startUtc.isBefore(testMeta().enabledAtUtc))
        assertNull(resolver.previous(all, now))
        assertNull(resolver.next(all, now))
    }

    @Test
    fun `ALL may begin exactly at the cutoff when the first current cell starts now`() {
        val resolver = PeriodResolver(testMeta())
        val now = Instant.parse("2026-01-01T12:00:00Z")
        val all = resolver.resolveAll(now, now)

        assertEquals(now, all.startUtc)
        assertEquals(now, all.queryEndUtcExclusive)
        assertTrue(all.startUtc == all.endUtcExclusive)
    }
}
