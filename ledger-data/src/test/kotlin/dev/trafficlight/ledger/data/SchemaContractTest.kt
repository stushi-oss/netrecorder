package dev.trafficlight.ledger.data

import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SchemaContractTest {
    @Test
    fun `Room schema versions 1 and 2 are exported with every ledger responsibility`() {
        assertTrue(File("schemas/dev.trafficlight.ledger.data.LedgerDatabase/1.json").isFile)
        val file = File("schemas/dev.trafficlight.ledger.data.LedgerDatabase/2.json")
        assertTrue("missing exported Room schema: ${file.absolutePath}", file.isFile)
        val schema = JSONObject(file.readText())
        val database = schema.getJSONObject("database")
        assertEquals(2, database.getInt("version"))
        assertTrue(database.getString("identityHash").matches(Regex("[0-9a-f]{32}")))
        val entities = database.getJSONArray("entities")
        val tables = (0 until entities.length()).map { entities.getJSONObject(it).getString("tableName") }.toSet()
        assertEquals(
            setOf(
                "ledger_meta", "ledger_submission", "capture_attempt", "cell_revision", "component_bytes", "attribution", "coverage_gap",
                "app_identity", "installation_epoch", "presentation_snapshot", "canonical_cell", "provisional_cell",
            ),
            tables,
        )
        val serialized = schema.toString()
        assertTrue(serialized.contains("CREATE UNIQUE INDEX"))
        assertTrue(serialized.contains("index_ledger_submission_ledgerId_recordClass_fingerprint"))
        assertFalse(serialized.contains("CREATE TRIGGER"))
        assertTrue(serialized.contains("coverageStartUtc"))
        assertTrue(serialized.contains("coverageEndUtcExclusive"))
        assertTrue(serialized.contains("coverageSource"))
    }
}
