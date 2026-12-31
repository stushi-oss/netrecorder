package dev.trafficlight.ledger.data

import android.content.Context
import androidx.room3.Room
import androidx.test.core.app.ApplicationProvider
import dev.trafficlight.ledger.model.AppIdentity
import dev.trafficlight.ledger.model.AttributionResolution
import dev.trafficlight.ledger.model.CellKey
import dev.trafficlight.ledger.model.CellSubmission
import dev.trafficlight.ledger.model.CoverageStatus
import dev.trafficlight.ledger.model.Grain
import dev.trafficlight.ledger.model.LedgerId
import dev.trafficlight.ledger.model.LedgerMeta
import dev.trafficlight.ledger.model.LedgerQueryEngine
import dev.trafficlight.ledger.model.PeriodRequest
import dev.trafficlight.ledger.model.PresentationSnapshot
import dev.trafficlight.ledger.model.RangeKind
import dev.trafficlight.ledger.model.RawBytes
import dev.trafficlight.ledger.model.RawComponent
import dev.trafficlight.ledger.model.RecordClass
import dev.trafficlight.ledger.model.SnapshotId
import dev.trafficlight.ledger.model.SourceStatus
import dev.trafficlight.ledger.model.SubjectId
import dev.trafficlight.ledger.model.Transport
import dev.trafficlight.ledger.model.Trigger
import dev.trafficlight.ledger.model.WeekStart
import dev.trafficlight.ledger.model.dayWindow
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.Locale
import kotlin.random.Random
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Opt-in reproducible storage benchmark: -PledgerBenchmark=true.
 * It inserts every generated day through the real repository transaction and
 * measures a real Room file. The fixed seed and calendar make sizes repeatable;
 * timings are machine-specific and are recorded in the Phase 1 contract doc.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LedgerCapacityBenchmarkTest {
    @Test
    fun `benchmark 100 applications for three and five years`() = runBlocking {
        assumeTrue(System.getProperty("ledgerBenchmark") == "true")
        val context: Context = ApplicationProvider.getApplicationContext()
        val results = listOf(benchmark(context, 3), benchmark(context, 5))
        val report = File("build/reports/ledger-capacity-benchmark.txt")
        report.parentFile?.mkdirs()
        report.writeText(results.joinToString("\n") { result ->
            buildString {
                append("years=${result.years} days=${result.days} apps=100 transports=2 ").append('\n')
                append("revisions=${result.revisions} components=${result.components} attributions=${result.attributions} canonical=${result.canonical} submissions=${result.submissions} attempts=${result.counts.attempts} identities=${result.counts.identities} presentations=${result.counts.presentations}").append('\n')
                append("databaseBytes=${result.databaseBytes} databaseMiB=${String.format(Locale.ROOT, "%.2f", result.databaseBytes / 1048576.0)}").append('\n')
                append("populateMs=${result.populateMs} overviewAllMs=${result.overviewMs} rankingAllMs=${result.rankingMs}").append('\n')
            }
        })
        results.forEach { println("LEDGER_BENCHMARK $it") }
    }

    private suspend fun benchmark(context: Context, years: Int): Result {
        val name = "ledger-capacity-${years}y.db"
        val file = context.getDatabasePath(name)
        file.parentFile?.mkdirs()
        listOf(file, File(file.path + "-wal"), File(file.path + "-shm")).forEach { it.delete() }
        val startDate = LocalDate.of(2026 - years, 1, 1)
        val endDate = LocalDate.of(2026, 1, 1)
        val now = Instant.parse("2026-01-02T00:00:00Z")
        val ledgerId = LedgerId("capacity-$years-years")
        val meta = LedgerMeta(
            ledgerId, startDate.atStartOfDay(ZoneOffset.UTC).toInstant(), ZoneOffset.UTC,
            RoomLedgerRepository.LEDGER_RULES_VERSION, RoomLedgerRepository.LEDGER_SCHEMA_VERSION, WeekStart.MONDAY,
        )
        val apps = (0 until 100).map { index ->
            val subject = SubjectId("capacity-app-$index")
            subject to AppIdentity.application(subject, 0, "capacity.app.$index")
        }

        var database = openFile(context, name)
        var repository = RoomLedgerRepository(database)
        val populateStart = System.nanoTime()
        repository.initializeLedger(meta)
        apps.forEachIndexed { index, (subject, identity) ->
            repository.recordIdentity(identity)
            repository.recordPresentation(
                PresentationSnapshot(SnapshotId("capacity-label-$index"), subject, meta.enabledAtUtc, "Capacity App $index", "capacity-icon-$index"),
            )
        }
        val random = Random(0x71A1C0DE)
        var days = 0
        var ordinal = 0
        var date = startDate
        while (date.isBefore(endDate)) {
            days += 1
            val (startUtc, endUtc) = dayWindow(date, ZoneOffset.UTC)
            Transport.entries.forEach { transport ->
                val components = apps.mapIndexed { index, (subject, _) ->
                    val bytes = RawBytes(random.nextInt(1, 1_000_000).toLong(), random.nextInt(1, 1_000_000).toLong())
                    Triple(10_000 + index, bytes, AttributionResolution.app(10_000 + index, subject))
                }
                val device = RawBytes(components.sumOf { it.second.txBytes }, components.sumOf { it.second.rxBytes })
                val observedAt = now.plusMillis(ordinal.toLong() * 2)
                ordinal += 1
                val submission = CellSubmission(
                    ledgerId = ledgerId,
                    recordClass = RecordClass.ACCEPTED,
                    key = CellKey(ledgerId, Grain.DAY, startUtc, endUtc, transport),
                    ledgerDay = date,
                    observedAtUtc = observedAt,
                    trigger = Trigger.BACKFILL,
                    durationMs = 50,
                    sourceStatus = SourceStatus.OK,
                    coverageStatus = CoverageStatus.REPORTED,
                    deviceBytes = device,
                    components = components.map { RawComponent(it.first, it.second) },
                    attributions = components.map { it.third },
                )
                val result = repository.submit(submission)
                check(result is dev.trafficlight.ledger.model.CommitResult.CanonicalInserted) { "unexpected $result" }
            }
            date = date.plusDays(1)
        }
        val counts = repository.rowCounts()
        database.close()
        val populateMs = (System.nanoTime() - populateStart) / 1_000_000
        val databaseBytes = file.length()

        database = openFile(context, name)
        repository = RoomLedgerRepository(database)
        val engine = LedgerQueryEngine(repository) { now }
        val request = PeriodRequest(RangeKind.ALL, endDate.minusDays(1), ledgerId)
        var mark = System.nanoTime()
        val overview = engine.overview(request)
        val overviewMs = (System.nanoTime() - mark) / 1_000_000
        mark = System.nanoTime()
        val ranking = engine.ranking(request)
        val rankingMs = (System.nanoTime() - mark) / 1_000_000
        assertEquals(100L * days * 2, counts.components)
        assertEquals(days.toLong() * 2, counts.revisions)
        assertTrue(overview.cellular.acceptedBytes!!.totalBytes.signum() > 0)
        assertTrue(overview.wifi.acceptedBytes!!.totalBytes.signum() > 0)
        assertEquals(true, ranking.rankingComplete)
        database.close()
        return Result(years, days, counts, databaseBytes, populateMs, overviewMs, rankingMs)
    }

    private fun openFile(context: Context, name: String): LedgerDatabase =
        Room.databaseBuilder(context.applicationContext, LedgerDatabase::class.java, name)
            .allowMainThreadQueries()
            .build()

    private data class Result(
        val years: Int,
        val days: Int,
        val counts: LedgerRowCounts,
        val databaseBytes: Long,
        val populateMs: Long,
        val overviewMs: Long,
        val rankingMs: Long,
    ) {
        val revisions get() = counts.revisions
        val components get() = counts.components
        val attributions get() = counts.attributions
        val canonical get() = counts.canonicalCells
        val submissions get() = counts.submissions
    }
}
