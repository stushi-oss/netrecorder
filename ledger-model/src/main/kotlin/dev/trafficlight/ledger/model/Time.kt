package dev.trafficlight.ledger.model

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.TemporalAdjusters
import java.time.temporal.ChronoUnit

enum class WeekStart(val dayOfWeek: DayOfWeek) {
    MONDAY(DayOfWeek.MONDAY),
    SUNDAY(DayOfWeek.SUNDAY),
}

data class LedgerMeta(
    val ledgerId: LedgerId,
    val enabledAtUtc: Instant,
    val zoneId: ZoneId,
    val rulesVersion: Int,
    val schemaVersion: Int,
    val weekStart: WeekStart = WeekStart.MONDAY,
) {
    init {
        require(rulesVersion > 0) { "rulesVersion must be positive" }
        require(schemaVersion > 0) { "schemaVersion must be positive" }
    }
}

enum class RangeKind { DAY, WEEK, MONTH, YEAR, ALL }

data class PeriodRequest(
    val kind: RangeKind,
    val anchorLocalDate: LocalDate,
    val ledgerId: LedgerId,
)

/**
 * A frozen request. [startUtc, queryEndUtcExclusive) is the query window;
 * [endUtcExclusive] is the natural period boundary. ALL has no natural end,
 * so its nominal and query end are both [asOfUtc].
 */
data class PeriodWindow(
    val ledgerId: LedgerId,
    val kind: RangeKind,
    val anchorLocalDate: LocalDate,
    val zoneId: ZoneId,
    val weekStart: WeekStart,
    val startUtc: Instant,
    val endUtcExclusive: Instant,
    val queryEndUtcExclusive: Instant,
    val asOfUtc: Instant,
    val label: String,
) {
    init {
        require(!startUtc.isBefore(Instant.MIN)) { "start underflow" }
        require(startUtc.isBefore(endUtcExclusive) || kind == RangeKind.ALL && startUtc == endUtcExclusive) {
            "natural periods must be non-empty; ALL may begin exactly at its cutoff"
        }
        require(!queryEndUtcExclusive.isBefore(startUtc)) { "query end precedes start" }
        require(!queryEndUtcExclusive.isAfter(endUtcExclusive)) { "query crosses natural boundary" }
    }

    val isCurrent: Boolean get() = queryEndUtcExclusive.isBefore(endUtcExclusive)

    fun overlaps(startUtc: Instant, endUtcExclusive: Instant): Boolean =
        startUtc.isBefore(queryEndUtcExclusive) && endUtcExclusive.isAfter(startUtc)

    companion object {
        fun contains(window: PeriodWindow, utc: Instant): Boolean =
            !utc.isBefore(window.startUtc) && utc.isBefore(window.queryEndUtcExclusive)
    }
}

/** Calendar arithmetic is always performed in the ledger's fixed zone. */
class PeriodResolver(private val meta: LedgerMeta) {
    init { require(meta.schemaVersion > 0) }

    fun today(nowUtc: Instant): LocalDate = nowUtc.atZone(meta.zoneId).toLocalDate()

    fun resolve(request: PeriodRequest, nowUtc: Instant): PeriodWindow {
        require(request.ledgerId == meta.ledgerId) { "request belongs to another ledger" }
        val today = today(nowUtc)
        require(!request.anchorLocalDate.isAfter(today)) { "future periods are not addressable" }

        if (request.kind == RangeKind.ALL) {
            throw IllegalArgumentException("ALL requires the earliest stored evidence; use resolveAll")
        }

        val natural = natural(request.kind, request.anchorLocalDate)
        val queryEnd = minInstant(natural.second, nowUtc)
        return PeriodWindow(
            ledgerId = meta.ledgerId,
            kind = request.kind,
            anchorLocalDate = natural.third,
            zoneId = meta.zoneId,
            weekStart = meta.weekStart,
            startUtc = natural.first,
            endUtcExclusive = natural.second,
            queryEndUtcExclusive = queryEnd,
            asOfUtc = nowUtc,
            label = label(request.kind, natural.third),
        )
    }

    /** Resolves ALL from the earliest stored evidence, including backfill. */
    fun resolveAll(nowUtc: Instant, earliestEvidenceUtc: Instant): PeriodWindow {
        require(!earliestEvidenceUtc.isAfter(nowUtc)) { "earliest evidence is in the future" }
        return PeriodWindow(
            ledgerId = meta.ledgerId,
            kind = RangeKind.ALL,
            anchorLocalDate = today(nowUtc),
            zoneId = meta.zoneId,
            weekStart = meta.weekStart,
            startUtc = earliestEvidenceUtc,
            endUtcExclusive = nowUtc,
            queryEndUtcExclusive = nowUtc,
            asOfUtc = nowUtc,
            label = "All history",
        )
    }

    fun previous(window: PeriodWindow, nowUtc: Instant): PeriodWindow? = shift(window, -1, nowUtc)

    /** Returns null at the current natural period, so navigation cannot enter the future. */
    fun next(window: PeriodWindow, nowUtc: Instant): PeriodWindow? = shift(window, 1, nowUtc)

    private fun shift(window: PeriodWindow, delta: Long, nowUtc: Instant): PeriodWindow? {
        require(window.ledgerId == meta.ledgerId) { "window belongs to another ledger" }
        if (window.kind == RangeKind.ALL) return null
        val movedAnchor = when (window.kind) {
            RangeKind.DAY -> window.anchorLocalDate.plusDays(delta)
            RangeKind.WEEK -> window.anchorLocalDate.plusWeeks(delta)
            RangeKind.MONTH -> window.anchorLocalDate.plusMonths(delta)
            RangeKind.YEAR -> window.anchorLocalDate.plusYears(delta)
            RangeKind.ALL -> error("handled above")
        }
        val currentStart = natural(window.kind, today(nowUtc)).first
        val moved = natural(window.kind, movedAnchor)
        if (delta > 0 && moved.first.isAfter(currentStart)) return null
        return resolve(PeriodRequest(window.kind, movedAnchor, meta.ledgerId), nowUtc)
    }

    private fun natural(kind: RangeKind, date: LocalDate): Triple<Instant, Instant, LocalDate> {
        val anchor: LocalDate
        val endDate: LocalDate
        when (kind) {
            RangeKind.DAY -> { anchor = date; endDate = date.plusDays(1) }
            RangeKind.WEEK -> {
                anchor = date.with(TemporalAdjusters.previousOrSame(meta.weekStart.dayOfWeek))
                endDate = anchor.plusWeeks(1)
            }
            RangeKind.MONTH -> {
                anchor = date.withDayOfMonth(1)
                endDate = anchor.plusMonths(1)
            }
            RangeKind.YEAR -> {
                anchor = date.withDayOfYear(1)
                endDate = anchor.plusYears(1)
            }
            RangeKind.ALL -> error("ALL is handled separately")
        }
        return Triple(startOfDay(anchor), startOfDay(endDate), anchor)
    }

    private fun startOfDay(date: LocalDate): Instant = date.atStartOfDay(meta.zoneId).toInstant()

    private fun label(kind: RangeKind, anchor: LocalDate): String = when (kind) {
        RangeKind.DAY -> anchor.format(DateTimeFormatter.ISO_LOCAL_DATE)
        RangeKind.WEEK -> "Week of $anchor"
        RangeKind.MONTH -> anchor.format(DateTimeFormatter.ofPattern("yyyy-MM"))
        RangeKind.YEAR -> anchor.year.toString()
        RangeKind.ALL -> "All history"
    }

    private fun minInstant(a: Instant, b: Instant): Instant = if (a <= b) a else b
}

fun dayWindow(date: LocalDate, zoneId: ZoneId): Pair<Instant, Instant> =
    date.atStartOfDay(zoneId).toInstant() to date.plusDays(1).atStartOfDay(zoneId).toInstant()

fun hourWindows(date: LocalDate, zoneId: ZoneId): List<Pair<Instant, Instant>> {
    val start = date.atStartOfDay(zoneId).toInstant()
    val end = date.plusDays(1).atStartOfDay(zoneId).toInstant()
    val result = mutableListOf<Pair<Instant, Instant>>()
    var cursor = start
    while (cursor.isBefore(end)) {
        val next = cursor.plus(1, ChronoUnit.HOURS)
        result += cursor to (if (next.isAfter(end)) end else next)
        cursor = next
    }
    return result
}
