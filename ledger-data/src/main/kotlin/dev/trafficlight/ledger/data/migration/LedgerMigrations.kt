package dev.trafficlight.ledger.data.migration

import androidx.room3.migration.Migration
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.execSQL

/**
 * Explicit, on-device migrations for the durable ledger. There is deliberately
 * no destructive fallback: a missing migration must fail instead of erasing
 * captured history.
 */
object LedgerMigrations {
    @JvmField
    val MIGRATION_1_2: Migration = object : Migration(1, 2) {
        override suspend fun migrate(connection: SQLiteConnection) {
            // Null is the legacy marker: migrated v1 rows predate partial-day
            // coverage and remain complete natural cells in the read contract.
            connection.execSQL("ALTER TABLE cell_revision ADD COLUMN coverageStartUtc INTEGER")
            connection.execSQL("ALTER TABLE cell_revision ADD COLUMN coverageEndUtcExclusive INTEGER")
            connection.execSQL("ALTER TABLE cell_revision ADD COLUMN coverageSource TEXT")
            connection.execSQL("UPDATE ledger_meta SET schemaVersion = 2, rulesVersion = 2")
        }
    }
}
