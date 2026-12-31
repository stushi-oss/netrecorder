package dev.trafficlight.ledger.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import dev.trafficlight.ledger.model.AttributionKind
import dev.trafficlight.ledger.model.Consistency
import dev.trafficlight.ledger.model.CoverageWindowSource
import dev.trafficlight.ledger.model.Grain
import dev.trafficlight.ledger.model.LedgerId
import dev.trafficlight.ledger.model.SourceStatus
import dev.trafficlight.ledger.model.dayWindow
import java.io.File
import java.math.BigInteger
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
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
class LedgerMigrationTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private val databaseName = LedgerDatabase.DATABASE_NAME

    @Before
    fun cleanBefore() {
        context.deleteDatabase(databaseName)
    }

    @After
    fun cleanAfter() {
        context.deleteDatabase(databaseName)
    }

    @Test
    fun `real schema v1 sample migrates to v2 without losing facts and reads as legacy natural coverage`() = runBlocking {
        createV1Sample()
        val database = LedgerDatabase.open(context)
        try {
            val repository = RoomLedgerRepository(database)
            val ledgerId = LedgerId("legacy-ledger")
            val meta = repository.ledgerMeta(ledgerId)!!
            assertEquals(2, meta.schemaVersion)
            assertEquals(2, meta.rulesVersion)
            val date = LocalDate.of(2026, 1, 5)
            val (start, end) = dayWindow(date, ZoneOffset.UTC)
            val row = repository.acceptedCells(ledgerId, start, end).single()
            assertEquals(Grain.DAY, row.key.grain)
            assertEquals(SourceStatus.OK, row.sourceStatus)
            assertEquals(Consistency.DEVICE_GREATER, row.consistency)
            assertEquals(BigInteger.valueOf(300), row.deviceBytes!!.totalBytes)
            assertEquals(listOf(10_001), row.components!!.map { it.rawUid })
            assertEquals(AttributionKind.UNATTRIBUTED, row.attributions.single().kind)
            assertEquals(CoverageWindowSource.LEGACY_NATURAL, row.observedWindow.source)
            assertEquals(start, row.observedWindow.coverageStartUtc)
            assertEquals(end, row.observedWindow.coverageEndUtcExclusive)
            assertEquals(false, row.observedWindow.isPartialFor(row.key))
            assertEquals(1L, repository.rowCounts().canonicalCells)
        } finally {
            database.close()
        }

        val raw = SQLiteDatabase.openDatabase(context.getDatabasePath(databaseName).path, null, SQLiteDatabase.OPEN_READONLY)
        try {
            assertEquals("ok", raw.rawQuery("PRAGMA integrity_check", null).use { cursor ->
                cursor.moveToFirst()
                cursor.getString(0)
            })
            assertEquals(0, raw.rawQuery("PRAGMA foreign_key_check", null).use { it.count })
            val columns = raw.rawQuery("PRAGMA table_info(cell_revision)", null).use { cursor ->
                buildList {
                    while (cursor.moveToNext()) add(cursor.getString(cursor.getColumnIndexOrThrow("name")))
                }
            }
            assertTrue(columns.containsAll(listOf("coverageStartUtc", "coverageEndUtcExclusive", "coverageSource")))
        } finally {
            raw.close()
        }
    }

    private fun createV1Sample() {
        val path = context.getDatabasePath(databaseName)
        path.parentFile?.mkdirs()
        val file = File("schemas/dev.trafficlight.ledger.data.LedgerDatabase/1.json")
        assertTrue("missing v1 schema sample ${file.absolutePath}", file.isFile)
        val schema = JSONObject(file.readText()).getJSONObject("database")
        val database = SQLiteDatabase.openOrCreateDatabase(path, null)
        try {
            val entities = schema.getJSONArray("entities")
            for (entityIndex in 0 until entities.length()) {
                val entity = entities.getJSONObject(entityIndex)
                val table = entity.getString("tableName")
                database.execSQL(entity.getString("createSql").replace("\${TABLE_NAME}", table))
                val indices = entity.optJSONArray("indices") ?: continue
                for (index in 0 until indices.length()) {
                    val indexObject = indices.getJSONObject(index)
                    database.execSQL(indexObject.getString("createSql").replace("\${TABLE_NAME}", table))
                }
            }
            val setup = schema.getJSONArray("setupQueries")
            for (index in 0 until setup.length()) database.execSQL(setup.getString(index))
            database.version = 1

            val ledgerId = "legacy-ledger"
            val date = LocalDate.of(2026, 1, 5)
            val (start, end) = dayWindow(date, ZoneOffset.UTC)
            val observed = Instant.parse("2026-01-06T00:05:00Z").toEpochMilli()
            database.insertOrThrow("ledger_meta", null, ContentValues().apply {
                put("ledgerId", ledgerId)
                put("enabledAtUtc", Instant.parse("2026-01-01T00:00:00Z").toEpochMilli())
                put("zoneId", "UTC")
                put("rulesVersion", 1)
                put("schemaVersion", 1)
                put("weekStart", "MONDAY")
            })
            database.insertOrThrow("ledger_submission", null, ContentValues().apply {
                put("submissionId", "sub-legacy")
                put("ledgerId", ledgerId)
                put("recordClass", "ACCEPTED")
                put("fingerprint", "legacy-fingerprint")
                put("observedAtUtc", observed)
                put("trigger", "WORKER")
                put("durationMs", 17)
                put("sourceStatus", "OK")
                put("coverageStatus", "REPORTED")
                putNull("errorSummary")
                put("revisionId", "rev-legacy")
            })
            database.insertOrThrow("cell_revision", null, ContentValues().apply {
                put("revisionId", "rev-legacy")
                put("submissionId", "sub-legacy")
                put("ledgerId", ledgerId)
                put("recordClass", "ACCEPTED")
                put("grain", "DAY")
                put("startUtc", start.toEpochMilli())
                put("endUtcExclusive", end.toEpochMilli())
                put("ledgerDayEpochDay", date.toEpochDay())
                put("transport", "WIFI")
                put("observedAtUtc", observed)
                put("trigger", "WORKER")
                put("durationMs", 17)
                put("sourceStatus", "OK")
                put("coverageStatus", "REPORTED")
                put("deviceTxBytes", 100)
                put("deviceRxBytes", 200)
                put("componentTxBytes", "100")
                put("componentRxBytes", "100")
                put("differenceTxBytes", "0")
                put("differenceRxBytes", "100")
                put("consistency", "DEVICE_GREATER")
                putNull("errorSummary")
                put("state", "ACCEPTED")
                putNull("conflictReason")
            })
            database.insertOrThrow("component_bytes", null, ContentValues().apply {
                put("revisionId", "rev-legacy")
                put("componentOrdinal", 0)
                put("rawUid", 10_001)
                put("txBytes", 100)
                put("rxBytes", 100)
            })
            database.insertOrThrow("attribution", null, ContentValues().apply {
                put("revisionId", "rev-legacy")
                put("rawUid", 10_001)
                put("kind", "UNATTRIBUTED")
                put("status", "UNMAPPED")
                putNull("subjectId")
                putNull("detail")
            })
            database.insertOrThrow("canonical_cell", null, ContentValues().apply {
                put("ledgerId", ledgerId)
                put("grain", "DAY")
                put("startUtc", start.toEpochMilli())
                put("endUtcExclusive", end.toEpochMilli())
                put("transport", "WIFI")
                put("revisionId", "rev-legacy")
                put("ledgerDayEpochDay", date.toEpochDay())
                putNull("sealedAtUtc")
            })
        } finally {
            database.close()
        }
    }
}
