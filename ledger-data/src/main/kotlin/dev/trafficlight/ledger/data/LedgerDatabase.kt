package dev.trafficlight.ledger.data

import android.content.Context
import androidx.room3.Database
import androidx.room3.Room
import androidx.room3.RoomDatabase
import dev.trafficlight.ledger.data.migration.LedgerMigrations

@Database(
    entities = [
        LedgerMetaEntity::class,
        SubmissionEntity::class,
        CaptureAttemptEntity::class,
        RevisionEntity::class,
        ComponentEntity::class,
        AttributionEntity::class,
        CoverageGapEntity::class,
        AppIdentityEntity::class,
        InstallationEpochEntity::class,
        PresentationSnapshotEntity::class,
        CanonicalCellEntity::class,
        ProvisionalCellEntity::class,
    ],
    version = 2,
    exportSchema = true,
)
abstract class LedgerDatabase : RoomDatabase() {
    abstract fun ledgerDao(): LedgerDao

    companion object {
        const val DATABASE_NAME = "usage_ledger.db"

        fun open(context: Context): LedgerDatabase =
            Room.databaseBuilder(context.applicationContext, LedgerDatabase::class.java, DATABASE_NAME)
                .addMigrations(LedgerMigrations.MIGRATION_1_2)
                .build()

        fun inMemory(context: Context): LedgerDatabase =
            Room.inMemoryDatabaseBuilder(context.applicationContext, LedgerDatabase::class.java)
                .allowMainThreadQueries()
                .build()
    }
}
