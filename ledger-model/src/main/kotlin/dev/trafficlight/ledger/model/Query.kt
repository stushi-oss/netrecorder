package dev.trafficlight.ledger.model

import java.math.BigDecimal
import java.math.BigInteger
import java.math.RoundingMode
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId

interface LedgerReadStore {
    suspend fun ledgerMeta(ledgerId: LedgerId): LedgerMeta?
    suspend fun earliestEvidenceStart(ledgerId: LedgerId): Instant?
    suspend fun acceptedCells(ledgerId: LedgerId, startUtc: Instant, endUtcExclusive: Instant): List<CellRevision>
    suspend fun provisionalCells(ledgerId: LedgerId, startUtc: Instant, endUtcExclusive: Instant): List<CellRevision>
    suspend fun coverageGaps(ledgerId: LedgerId, startUtc: Instant, endUtcExclusive: Instant): List<CoverageGap>
    suspend fun presentationSnapshots(subjectId: SubjectId): List<PresentationSnapshot>
}

data class UsageSlice(
    val transport: Transport?,
    val acceptedBytes: BigBytes?,
    val provisionalBytes: BigBytes?,
    val quality: DataQuality,
)

data class TrafficOverview(
    val period: PeriodWindow,
    val cellular: UsageSlice,
    val wifi: UsageSlice,
    val gaps: List<CoverageGap>,
)

enum class TrendGrain { HOUR, DAY, MONTH }

data class TrendPoint(
    val startUtc: Instant,
    val endUtcExclusive: Instant,
    val cellular: UsageSlice,
    val wifi: UsageSlice,
)

data class TrendSeries(
    val period: PeriodWindow,
    val grain: TrendGrain,
    val points: List<TrendPoint>,
    val finerTrendAvailable: Boolean,
    val quality: DataQuality,
)

enum class SubjectKind { APPLICATION, HOTSPOT, OTHER_USER, UNATTRIBUTED, SYSTEM_OR_SPECIAL, SHARED_OR_UNRESOLVED }

data class RankSubject(val kind: SubjectKind, val subjectId: SubjectId? = null) {
    init { require((kind == SubjectKind.APPLICATION) == (subjectId != null)) { "only applications carry a subject id" } }
}

data class RankRow(
    val subject: RankSubject,
    val acceptedCellular: BigBytes?,
    val acceptedWifi: BigBytes?,
    val provisionalCellular: BigBytes?,
    val provisionalWifi: BigBytes?,
    val shareOfAcceptedDevice: BigDecimal?,
)

data class RankingResult(
    val period: PeriodWindow,
    val rows: List<RankRow>,
    val acceptedDeviceCellular: BigBytes?,
    val acceptedDeviceWifi: BigBytes?,
    val acceptedDeviceTotal: BigBytes?,
    val rankingComplete: Boolean,
    val quality: DataQuality,
    val gaps: List<CoverageGap>,
)

data class AppDetail(
    val subjectId: SubjectId,
    val presentation: PresentationSelection,
    val period: PeriodWindow,
    val total: UsageSlice,
    val composition: List<UsageSlice>,
    val trend: TrendSeries,
    val quality: DataQuality,
)

/**
 * The sole reference implementation for period, quality, trend, rank and
 * detail semantics. Room only supplies canonical records; it does not add.
 */
class LedgerQueryEngine(
    private val store: LedgerReadStore,
    private val clock: () -> Instant,
) {
    suspend fun resolve(request: PeriodRequest): PeriodWindow {
        val now = clock()
        val meta = requireMeta(request.ledgerId)
        val resolver = PeriodResolver(meta)
        if (request.kind != RangeKind.ALL) return resolver.resolve(request, now)
        require(!request.anchorLocalDate.isAfter(resolver.today(now))) { "future periods are not addressable" }
        val earliest = store.earliestEvidenceStart(request.ledgerId)
            ?: meta.enabledAtUtc.atZone(meta.zoneId).toLocalDate().atStartOfDay(meta.zoneId).toInstant()
        return resolver.resolveAll(now, earliest)
    }

    suspend fun overview(request: PeriodRequest): TrafficOverview = overview(resolve(request))

    suspend fun overview(window: PeriodWindow): TrafficOverview {
        val data = load(window)
        val selected = selectTotals(window, data)
        return TrafficOverview(
            period = window,
            cellular = slice(Transport.CELLULAR, selected, data.gaps, window.startUtc, window.queryEndUtcExclusive),
            wifi = slice(Transport.WIFI, selected, data.gaps, window.startUtc, window.queryEndUtcExclusive),
            gaps = data.gaps,
        )
    }

    suspend fun trend(request: PeriodRequest): TrendSeries = trend(resolve(request))

    suspend fun trend(window: PeriodWindow): TrendSeries = buildTrend(window, subjectId = null)

    suspend fun ranking(request: PeriodRequest): RankingResult = ranking(resolve(request))

    suspend fun ranking(window: PeriodWindow): RankingResult {
        val data = load(window)
        val selected = selectTotals(window, data)
        val accepted = selected.accepted
        val provisional = selected.provisional
        val allBuckets = mutableMapOf<Pair<SubjectKind, SubjectId?>, MutableUsage>()

        accepted.forEach { revision -> addAttributed(revision, accepted = true, allBuckets) }
        provisional.forEach { revision -> addAttributed(revision, accepted = false, allBuckets) }

        val acceptedCellular = sumDevices(accepted.filter { it.key.transport == Transport.CELLULAR })
        val acceptedWifi = sumDevices(accepted.filter { it.key.transport == Transport.WIFI })
        val acceptedTotal = when {
            acceptedCellular != null && acceptedWifi != null -> acceptedCellular + acceptedWifi
            else -> null
        }
        val quality = aggregateQuality(accepted + provisional, data.gaps.size, provisional.isNotEmpty())
        val complete = accepted.isNotEmpty() &&
            data.gaps.isEmpty() &&
            !coverageSummary(accepted).isPartial &&
            accepted.all {
                it.sourceStatus == SourceStatus.OK &&
                    it.coverageStatus == CoverageStatus.REPORTED &&
                    it.consistency in setOf(Consistency.MATCHED, Consistency.DEVICE_GREATER)
            }
        val rows = allBuckets.map { (subject, usage) ->
            val row = RankRow(
                subject = RankSubject(subject.first, subject.second),
                acceptedCellular = usage.accepted[Transport.CELLULAR],
                acceptedWifi = usage.accepted[Transport.WIFI],
                provisionalCellular = usage.provisional[Transport.CELLULAR],
                provisionalWifi = usage.provisional[Transport.WIFI],
                shareOfAcceptedDevice = null,
            )
            row
        }.sortedWith(
            compareByDescending<RankRow> { rowTotal(it) }
                .thenBy { it.subject.kind.ordinal }
                .thenBy { it.subject.subjectId?.value ?: "" },
        ).map { row ->
            if (!complete || acceptedTotal == null || acceptedTotal.totalBytes.signum() <= 0) row
            else {
                val rowAccepted = rowAcceptedTotal(row)
                val numerator = if (rowAccepted == null) BigInteger.ZERO else rowAccepted.totalBytes
                val denominator: BigInteger = acceptedTotal.totalBytes
                row.copy(
                    shareOfAcceptedDevice = BigDecimal(numerator)
                        .divide(BigDecimal(denominator), 8, RoundingMode.HALF_UP),
                )
            }
        }
        return RankingResult(
            period = window,
            rows = rows,
            acceptedDeviceCellular = acceptedCellular,
            acceptedDeviceWifi = acceptedWifi,
            acceptedDeviceTotal = acceptedTotal,
            rankingComplete = complete,
            quality = quality,
            gaps = data.gaps,
        )
    }

    suspend fun appDetail(request: PeriodRequest, subjectId: SubjectId): AppDetail = appDetail(resolve(request), subjectId)

    suspend fun appDetail(window: PeriodWindow, subjectId: SubjectId): AppDetail {
        val data = load(window)
        val selected = selectTotals(window, data)
        val slices = Transport.entries.map { transport ->
            subjectSlice(transport, subjectId, selected, data.gaps, window.startUtc, window.queryEndUtcExclusive)
        }
        val allRecords = selected.accepted + selected.provisional
        return AppDetail(
            subjectId = subjectId,
            presentation = PresentationSelection.at(subjectId, store.presentationSnapshots(subjectId), window.queryEndUtcExclusive),
            period = window,
            total = UsageSlice(
                transport = null,
                acceptedBytes = sumSubjects(selected.accepted, subjectId),
                provisionalBytes = sumSubjects(selected.provisional, subjectId),
                quality = aggregateQuality(allRecords, data.gaps.size, selected.provisional.isNotEmpty()),
            ),
            composition = slices,
            trend = buildTrend(window, subjectId),
            quality = aggregateQuality(allRecords, data.gaps.size, selected.provisional.isNotEmpty()),
        )
    }

    private suspend fun buildTrend(window: PeriodWindow, subjectId: SubjectId?): TrendSeries {
        val data = load(window)
        val selected = selectTotals(window, data)
        val grain = when (window.kind) {
            RangeKind.DAY -> TrendGrain.HOUR
            RangeKind.WEEK, RangeKind.MONTH -> TrendGrain.DAY
            RangeKind.YEAR, RangeKind.ALL -> TrendGrain.MONTH
        }
        val availableHours = if (grain == TrendGrain.HOUR) {
            val hourlyProvisional = data.provisional.filter { provisional ->
                provisional.key.grain == Grain.HOUR && data.provisional.none { day ->
                    day.key.grain == Grain.DAY && day.key.transport == provisional.key.transport && day.ledgerDay == provisional.ledgerDay
                }
            }
            data.accepted.filter { it.key.grain == Grain.HOUR } + hourlyProvisional
        } else {
            emptyList()
        }
        val finerAvailable = grain == TrendGrain.HOUR && availableHours.isNotEmpty()
        val points = when (grain) {
            TrendGrain.HOUR -> pointsByHour(window, availableHours, data, subjectId)
            TrendGrain.DAY -> pointsByDay(window, selected, data, subjectId)
            TrendGrain.MONTH -> pointsByMonth(window, selected, data, subjectId)
        }
        return TrendSeries(
            window,
            grain,
            points,
            finerAvailable,
            aggregateQuality(selected.accepted + selected.provisional, data.gaps.size, selected.provisional.isNotEmpty()),
        )
    }

    private fun pointsByHour(
        window: PeriodWindow,
        records: List<CellRevision>,
        data: LoadedData,
        subjectId: SubjectId?,
    ): List<TrendPoint> = records.filter { it.key.grain == Grain.HOUR }
        .groupBy { it.key.startUtc to it.key.endUtcExclusive }
        .toSortedMap(compareBy<Pair<Instant, Instant>> { it.first })
        .map { (bounds, bucket) ->
            trendPoint(
                window,
                bounds.first,
                bounds.second,
                bucket.filter { it.recordClass == RecordClass.ACCEPTED },
                bucket.filter { it.recordClass == RecordClass.PROVISIONAL },
                data.gaps,
                subjectId,
            )
        }

    private fun pointsByDay(
        window: PeriodWindow,
        selected: Selected,
        data: LoadedData,
        subjectId: SubjectId?,
    ): List<TrendPoint> {
        val days = (selected.accepted + selected.provisional).map { it.ledgerDay }.distinct().sorted()
        return days.map { date ->
            val range = revisedRange(date, window)
            val accepted = selected.accepted.filter { it.ledgerDay == date && it.key.grain == Grain.DAY }
            val provisional = selected.provisional.filter { it.ledgerDay == date }
            trendPoint(window, range.first, range.second, accepted, provisional, data.gaps, subjectId)
        }
    }

    private fun pointsByMonth(
        window: PeriodWindow,
        selected: Selected,
        data: LoadedData,
        subjectId: SubjectId?,
    ): List<TrendPoint> {
        val months = (selected.accepted + selected.provisional).map { YearMonth.from(it.ledgerDay) }.distinct().sorted()
        return months.map { month ->
            val range = revisedRange(month, window)
            val accepted = selected.accepted.filter { YearMonth.from(it.ledgerDay) == month && it.key.grain == Grain.DAY }
            val provisional = selected.provisional.filter { YearMonth.from(it.ledgerDay) == month }
            trendPoint(window, range.first, range.second, accepted, provisional, data.gaps, subjectId)
        }
    }

    private fun revisedRange(date: LocalDate, window: PeriodWindow): Pair<Instant, Instant> {
        val naturalStart = date.atStartOfDay(window.zoneId).toInstant()
        val naturalEnd = date.plusDays(1).atStartOfDay(window.zoneId).toInstant()
        return maxInstant(window.startUtc, naturalStart) to minInstant(window.queryEndUtcExclusive, naturalEnd)
    }

    private fun revisedRange(month: YearMonth, window: PeriodWindow): Pair<Instant, Instant> {
        val date = month.atDay(1)
        val naturalStart = date.atStartOfDay(window.zoneId).toInstant()
        val naturalEnd = month.plusMonths(1).atDay(1).atStartOfDay(window.zoneId).toInstant()
        return maxInstant(window.startUtc, naturalStart) to minInstant(window.queryEndUtcExclusive, naturalEnd)
    }

    private fun trendPoint(
        window: PeriodWindow,
        start: Instant,
        end: Instant,
        accepted: List<CellRevision>,
        provisional: List<CellRevision>,
        gaps: List<CoverageGap>,
        subjectId: SubjectId?,
    ): TrendPoint = TrendPoint(
        startUtc = start,
        endUtcExclusive = end,
        cellular = if (subjectId == null) {
            slice(Transport.CELLULAR, Selected(accepted, provisional), gaps, start, end)
        } else {
            subjectBucketSlice(Transport.CELLULAR, subjectId, accepted, provisional, gaps, start, end)
        },
        wifi = if (subjectId == null) {
            slice(Transport.WIFI, Selected(accepted, provisional), gaps, start, end)
        } else {
            subjectBucketSlice(Transport.WIFI, subjectId, accepted, provisional, gaps, start, end)
        },
    )

    private fun subjectBucketSlice(
        transport: Transport,
        subjectId: SubjectId,
        accepted: List<CellRevision>,
        provisional: List<CellRevision>,
        gaps: List<CoverageGap>,
        start: Instant,
        end: Instant,
    ): UsageSlice {
        val a = accepted.filter { it.key.transport == transport }
        val p = provisional.filter { it.key.transport == transport }
        return UsageSlice(
            transport,
            sumSubjects(a, subjectId),
            sumSubjects(p, subjectId),
            aggregateQuality(a + p, gapCount(gaps, transport, start, end), p.isNotEmpty()),
        )
    }

    private fun subjectSlice(
        transport: Transport,
        subjectId: SubjectId,
        selected: Selected,
        gaps: List<CoverageGap>,
        start: Instant,
        end: Instant,
    ): UsageSlice = subjectBucketSlice(
        transport,
        subjectId,
        selected.accepted,
        selected.provisional,
        gaps,
        start,
        end,
    )

    private fun slice(
        transport: Transport,
        selected: Selected,
        gaps: List<CoverageGap>,
        start: Instant,
        end: Instant,
    ): UsageSlice {
        val accepted = selected.accepted.filter { it.key.transport == transport }
        val provisional = selected.provisional.filter { it.key.transport == transport }
        return UsageSlice(
            transport = transport,
            acceptedBytes = sumDevices(accepted),
            provisionalBytes = sumDevices(provisional),
            quality = aggregateQuality(
                accepted + provisional,
                gapCount(gaps, transport, start, end),
                provisional.isNotEmpty(),
            ),
        )
    }

    private fun selectTotals(window: PeriodWindow, data: LoadedData): Selected {
        val accepted = data.accepted.filter { it.key.grain == Grain.DAY }
        val grouped = data.provisional.groupBy { it.key.transport to it.ledgerDay }
        val provisional = grouped.flatMap { (_, revisions) ->
            val days = revisions.filter { it.key.grain == Grain.DAY }
            if (days.isNotEmpty()) days else revisions.filter { it.key.grain == Grain.HOUR }
        }
        return Selected(accepted, provisional)
    }

    private fun addAttributed(
        revision: CellRevision,
        accepted: Boolean,
        buckets: MutableMap<Pair<SubjectKind, SubjectId?>, MutableUsage>,
    ) {
        val components = revision.components ?: return
        val byUid = components.groupBy { it.rawUid }
        revision.attributions.forEach { attribution ->
            val amount = byUid[attribution.rawUid].orEmpty().fold(BigBytes.ZERO) { sum, component ->
                sum + BigBytes.of(component.bytes)
            }
            val subject = subjectFor(attribution)
            val usage = buckets.getOrPut(subject.kind to subject.subjectId) { MutableUsage() }
            val target = if (accepted) usage.accepted else usage.provisional
            target[revision.key.transport] = (target[revision.key.transport] ?: BigBytes.ZERO) + amount
        }
        val difference = revision.reconciliation.difference
        if (difference != null && difference.isNonNegative && difference != BigBytes.ZERO) {
            val usage = buckets.getOrPut(SubjectKind.UNATTRIBUTED to null) { MutableUsage() }
            val target = if (accepted) usage.accepted else usage.provisional
            target[revision.key.transport] = (target[revision.key.transport] ?: BigBytes.ZERO) + difference
        }
    }

    private fun subjectFor(attribution: AttributionResolution): RankSubject = when (attribution.kind) {
        AttributionKind.APP -> RankSubject(SubjectKind.APPLICATION, attribution.subjectId)
        AttributionKind.HOTSPOT -> RankSubject(SubjectKind.HOTSPOT)
        AttributionKind.OTHER_USER -> RankSubject(SubjectKind.OTHER_USER)
        AttributionKind.UNATTRIBUTED -> RankSubject(SubjectKind.UNATTRIBUTED)
        AttributionKind.SYSTEM_OR_SPECIAL -> RankSubject(SubjectKind.SYSTEM_OR_SPECIAL)
        AttributionKind.UNRESOLVED -> RankSubject(SubjectKind.SHARED_OR_UNRESOLVED)
    }

    private fun sumDevices(records: List<CellRevision>): BigBytes? {
        if (records.isEmpty() || records.any { it.deviceBytes == null }) return null
        return records.fold(BigBytes.ZERO) { sum, revision -> sum + BigBytes.of(revision.deviceBytes!!) }
    }

    private fun sumSubjects(records: List<CellRevision>, subjectId: SubjectId): BigBytes? {
        if (records.isEmpty() || records.any { it.components == null }) return null
        return records.fold(BigBytes.ZERO) { sum, revision ->
            val uids = revision.attributions.filter { it.kind == AttributionKind.APP && it.subjectId == subjectId }
                .map { it.rawUid }.toSet()
            sum + revision.components!!.filter { it.rawUid in uids }
                .fold(BigBytes.ZERO) { bytes, component -> bytes + BigBytes.of(component.bytes) }
        }
    }

    private fun gapCount(gaps: List<CoverageGap>, transport: Transport, start: Instant, end: Instant): Int =
        gaps.count { it.transport == transport && it.overlaps(start, end) }

    private suspend fun load(window: PeriodWindow): LoadedData {
        val accepted = store.acceptedCells(window.ledgerId, window.startUtc, window.queryEndUtcExclusive)
            .filter { it.state == RevisionState.ACCEPTED && it.key.overlaps(window.startUtc, window.queryEndUtcExclusive) }
        // Only a live range (or ALL) owns the provisional cell at asOf. A
        // closed historical day/week must not absorb the new day's provisional
        // into its quality or coverage merely because that pointer exists.
        val provisionalReadEnd = maxInstant(window.endUtcExclusive, window.asOfUtc.plusMillis(1))
        val provisional = if (window.isCurrent || window.kind == RangeKind.ALL) {
            store.provisionalCells(window.ledgerId, window.startUtc, provisionalReadEnd)
                .filter {
                    it.state == RevisionState.ACCEPTED &&
                        it.key.overlaps(window.startUtc, provisionalReadEnd) &&
                        !it.key.startUtc.isAfter(window.asOfUtc) &&
                        window.asOfUtc.isBefore(it.key.endUtcExclusive)
                }
        } else {
            emptyList()
        }
        val gaps = store.coverageGaps(window.ledgerId, window.startUtc, window.queryEndUtcExclusive)
            .filter { it.overlaps(window.startUtc, window.queryEndUtcExclusive) }
        return LoadedData(canonicalUnique(accepted), canonicalUnique(provisional), gaps)
    }

    /** Defensive deduplication at the seam: one transport/window/grain may contribute once. */
    private fun canonicalUnique(records: List<CellRevision>): List<CellRevision> =
        records.groupBy { it.key.storageKey }.mapValues { it.value.maxBy { revision -> revision.observedAtUtc } }.values.toList()

    private suspend fun requireMeta(ledgerId: LedgerId): LedgerMeta =
        store.ledgerMeta(ledgerId) ?: error("ledger ${ledgerId.value} does not exist")

    private fun minInstant(a: Instant, b: Instant): Instant = if (a < b) a else b
    private fun maxInstant(a: Instant, b: Instant): Instant = if (a > b) a else b

    private data class LoadedData(val accepted: List<CellRevision>, val provisional: List<CellRevision>, val gaps: List<CoverageGap>)
    private data class Selected(val accepted: List<CellRevision>, val provisional: List<CellRevision>)
    private class MutableUsage {
        val accepted = mutableMapOf<Transport, BigBytes>()
        val provisional = mutableMapOf<Transport, BigBytes>()
    }
}

private fun rowAcceptedTotal(row: RankRow): BigBytes? {
    val cellular = row.acceptedCellular
    val wifi = row.acceptedWifi
    return when {
        cellular != null && wifi != null -> cellular + wifi
        cellular != null -> cellular
        else -> wifi
    }
}

private fun rowTotal(row: RankRow): BigInteger {
    val accepted = rowAcceptedTotal(row)?.totalBytes ?: BigInteger.ZERO
    val provisionalCellular = row.provisionalCellular
    val provisionalWifi = row.provisionalWifi
    val provisional = when {
        provisionalCellular != null && provisionalWifi != null -> (provisionalCellular + provisionalWifi).totalBytes
        provisionalCellular != null -> provisionalCellular.totalBytes
        provisionalWifi != null -> provisionalWifi.totalBytes
        else -> BigInteger.ZERO
    }
    return accepted + provisional
}

/** Deterministic fake read store used by test doubles and contract tests. */
class InMemoryLedgerReadStore(meta: LedgerMeta) : LedgerReadStore {
    private val metadata = mutableMapOf(meta.ledgerId to meta)
    private val accepted = linkedMapOf<Pair<LedgerId, String>, CellRevision>()
    private val provisional = linkedMapOf<Pair<LedgerId, String>, CellRevision>()
    private val gaps = mutableListOf<CoverageGap>()
    private val snapshots = mutableListOf<PresentationSnapshot>()

    fun put(meta: LedgerMeta) { metadata[meta.ledgerId] = meta }

    fun putAccepted(revision: CellRevision) {
        require(revision.recordClass == RecordClass.ACCEPTED)
        accepted[revision.key.ledgerId to revision.key.storageKey] = revision.copy(state = RevisionState.ACCEPTED)
    }

    fun putProvisional(revision: CellRevision) {
        require(revision.recordClass == RecordClass.PROVISIONAL)
        provisional[revision.key.ledgerId to revision.key.storageKey] = revision.copy(state = RevisionState.ACCEPTED)
    }

    /** Mirrors a repository pointer move; callers explicitly model accepted replacing provisional. */
    fun removeProvisional(revision: CellRevision) {
        provisional.remove(revision.key.ledgerId to revision.key.storageKey)
    }

    fun addGap(gap: CoverageGap) { gaps += gap }
    fun addSnapshot(snapshot: PresentationSnapshot) { snapshots += snapshot }

    override suspend fun ledgerMeta(ledgerId: LedgerId): LedgerMeta? = metadata[ledgerId]

    override suspend fun earliestEvidenceStart(ledgerId: LedgerId): Instant? {
        val acceptedStart = accepted.values.filter { it.key.ledgerId == ledgerId }.minOfOrNull { it.observedWindow.coverageStartUtc }
        val gapStart = gaps.filter { it.ledgerId == ledgerId }.minOfOrNull { it.startUtc }
        return listOfNotNull(acceptedStart, gapStart).minOrNull()
    }

    override suspend fun acceptedCells(ledgerId: LedgerId, startUtc: Instant, endUtcExclusive: Instant): List<CellRevision> =
        accepted.values.filter { it.key.ledgerId == ledgerId && it.key.overlaps(startUtc, endUtcExclusive) }

    override suspend fun provisionalCells(ledgerId: LedgerId, startUtc: Instant, endUtcExclusive: Instant): List<CellRevision> =
        provisional.values.filter { it.key.ledgerId == ledgerId && it.key.overlaps(startUtc, endUtcExclusive) }

    override suspend fun coverageGaps(ledgerId: LedgerId, startUtc: Instant, endUtcExclusive: Instant): List<CoverageGap> =
        gaps.filter { it.ledgerId == ledgerId && it.overlaps(startUtc, endUtcExclusive) }

    override suspend fun presentationSnapshots(subjectId: SubjectId): List<PresentationSnapshot> =
        snapshots.filter { it.subjectId == subjectId }
}
