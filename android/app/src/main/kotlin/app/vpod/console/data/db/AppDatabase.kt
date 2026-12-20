package app.vpod.console.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * Единственный источник истины для UI (Е.1): vpod.db, схема v1 (18 таблиц, Е.2),
 * v2 (+ maintenance_state, Е.7) и v3 (+ hosts.user, этап 4).
 *
 * Только явные миграции: fallbackToDestructiveMigration запрещён (Е.7).
 * PRAGMA: WAL, synchronous=NORMAL, busy_timeout=5000, foreign_keys=ON,
 * auto_vacuum=INCREMENTAL; таблицы metric_sample, metric_rollup_5m,
 * metric_rollup_1h, event, task — WITHOUT ROWID (Е.2).
 */
@Database(
    entities = [
        HostEntity::class,
        HostCapabilityEntity::class,
        MetricDefEntity::class,
        EntityEntity::class,
        VmSnapshotEntity::class,
        DatastoreSnapshotEntity::class,
        NetworkSnapshotEntity::class,
        SensorSnapshotEntity::class,
        MetricSampleEntity::class,
        MetricRollup5mEntity::class,
        MetricRollup1hEntity::class,
        EventEntity::class,
        TaskEntity::class,
        AlertRuleEntity::class,
        AlertEventEntity::class,
        AuditLogEntity::class,
        PollStateEntity::class,
        RawPayloadEntity::class,
        MaintenanceStateEntity::class,
    ],
    version = 5,
    exportSchema = true,
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun hostDao(): HostDao
    abstract fun capabilityDao(): CapabilityDao
    abstract fun pollStateDao(): PollStateDao
    abstract fun entityDao(): EntityDao
    abstract fun metricDefDao(): MetricDefDao
    abstract fun metricSampleDao(): MetricSampleDao
    abstract fun rollupDao(): RollupDao
    abstract fun snapshotDao(): SnapshotDao
    abstract fun eventDao(): EventDao
    abstract fun taskDao(): TaskDao
    abstract fun auditLogDao(): AuditLogDao
    abstract fun alertRuleDao(): AlertRuleDao
    abstract fun alertEventDao(): AlertEventDao
    abstract fun rawPayloadDao(): RawPayloadDao
    abstract fun exportDao(): ExportDao
    abstract fun maintenanceDao(): MaintenanceDao
    abstract fun debugDao(): DebugDao

    companion object {
        const val NAME = "vpod.db"

        @Volatile
        private var instance: AppDatabase? = null

        /** Единственный экземпляр на процесс (vpod.db). */
        fun get(context: Context): AppDatabase {
            val current = instance
            if (current != null && current.isOpen) return current
            return synchronized(this) {
                val again = instance
                if (again != null && again.isOpen) return@synchronized again
                build(context.applicationContext).also { instance = it }
            }
        }

        /** Создать экземпляр БД (для тестов — отдельное имя или in-memory). */
        fun build(context: Context, name: String = NAME, inMemory: Boolean = false): AppDatabase {
            val builder = if (inMemory) {
                Room.inMemoryDatabaseBuilder(context.applicationContext, AppDatabase::class.java)
            } else {
                Room.databaseBuilder(context.applicationContext, AppDatabase::class.java, name)
            }
            return builder
                .addCallback(VPOD_CALLBACK)
                .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5)
                .setJournalMode(JournalMode.WRITE_AHEAD_LOGGING)
                .build()
        }

        /** v1 -> v2: добавлена служебная таблица maintenance_state. */
        val MIGRATION_1_2: Migration = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `maintenance_state` (" +
                        "`id` INTEGER NOT NULL, " +
                        "`lastDownsampleAt` INTEGER, " +
                        "`lastRetentionAt` INTEGER, " +
                        "`lastSizeCheckAt` INTEGER, " +
                        "`dbSizeBytes` INTEGER, " +
                        "`trimmedBySizeLimit` INTEGER NOT NULL, " +
                        "`lastTrimAt` INTEGER, " +
                        "PRIMARY KEY(`id`))",
                )
            }
        }

        /** v2 -> v3: hosts.user — логин ESXi для фонового восстановления сессии (Е.9: с дефолтом). */
        val MIGRATION_2_3: Migration = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `hosts` ADD COLUMN `user` TEXT NOT NULL DEFAULT ''")
            }
        }

        /**
         * v3 -> v4: карточка хоста (акцентный цвет, порядок перетаскивания) и
         * последний host.summary (hardware, режим обслуживания).
         */
        val MIGRATION_3_4: Migration = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `hosts` ADD COLUMN `accentColor` INTEGER NOT NULL DEFAULT -1")
                db.execSQL("ALTER TABLE `hosts` ADD COLUMN `sortOrder` INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE `hosts` ADD COLUMN `vendor` TEXT")
                db.execSQL("ALTER TABLE `hosts` ADD COLUMN `model` TEXT")
                db.execSQL("ALTER TABLE `hosts` ADD COLUMN `cpuModel` TEXT")
                db.execSQL("ALTER TABLE `hosts` ADD COLUMN `cpuMhz` REAL")
                db.execSQL("ALTER TABLE `hosts` ADD COLUMN `numCpuCores` INTEGER")
                db.execSQL("ALTER TABLE `hosts` ADD COLUMN `numCpuThreads` INTEGER")
                db.execSQL("ALTER TABLE `hosts` ADD COLUMN `numNics` INTEGER")
                db.execSQL("ALTER TABLE `hosts` ADD COLUMN `inMaintenanceMode` INTEGER")
            }
        }

        /** v4 -> v5: hosts.memorySizeBytes — объём ОЗУ хоста (Hardware → Memory). */
        val MIGRATION_4_5: Migration = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `hosts` ADD COLUMN `memorySizeBytes` INTEGER")
            }
        }

        private val VPOD_CALLBACK = object : Callback() {
            override fun onOpen(db: SupportSQLiteDatabase) {
                runCatching { db.execSQL("PRAGMA synchronous = NORMAL") }
                runCatching { db.execSQL("PRAGMA busy_timeout = 5000") }
                ensureIncrementalAutoVacuum(db)
                ensureWithoutRowid(db)
            }
        }

        private const val AUTO_VACUUM_INCREMENTAL = 2

        private fun autoVacuumMode(db: SupportSQLiteDatabase): Int =
            db.query("PRAGMA auto_vacuum").use { cursor ->
                if (cursor.moveToFirst()) cursor.getInt(0) else 0
            }

        /**
         * Режим auto_vacuum=INCREMENTAL включается один раз: PRAGMA + VACUUM
         * (SQLite применяет смену режима только после VACUUM). Для новой БД
         * таблицы ещё пусты, для существующей — данные сохраняются.
         */
        private fun ensureIncrementalAutoVacuum(db: SupportSQLiteDatabase) {
            if (autoVacuumMode(db) == AUTO_VACUUM_INCREMENTAL) return
            runCatching {
                db.execSQL("PRAGMA auto_vacuum = INCREMENTAL")
                db.execSQL("VACUUM")
            }
        }

        // --- WITHOUT ROWID (Е.2): Room не умеет задавать WITHOUT ROWID в @Entity ---

        private val WITHOUT_ROWID_TABLES = listOf(
            "metric_sample",
            "metric_rollup_5m",
            "metric_rollup_1h",
            "event",
            "task",
        )

        private val CREATE_WR = mapOf(
            "metric_sample" to
                "CREATE TABLE `metric_sample__wr` (" +
                "`metricId` INTEGER NOT NULL, `entityId` INTEGER NOT NULL, `ts` INTEGER NOT NULL, `value` REAL NOT NULL, " +
                "PRIMARY KEY(`metricId`, `entityId`, `ts`), " +
                "FOREIGN KEY(`metricId`) REFERENCES `metric_def`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE, " +
                "FOREIGN KEY(`entityId`) REFERENCES `entity`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE) WITHOUT ROWID",
            "metric_rollup_5m" to
                "CREATE TABLE `metric_rollup_5m__wr` (" +
                "`metricId` INTEGER NOT NULL, `entityId` INTEGER NOT NULL, `ts` INTEGER NOT NULL, " +
                "`valueAvg` REAL NOT NULL, `valueMin` REAL NOT NULL, `valueMax` REAL NOT NULL, `sampleCount` INTEGER NOT NULL, " +
                "PRIMARY KEY(`metricId`, `entityId`, `ts`), " +
                "FOREIGN KEY(`metricId`) REFERENCES `metric_def`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE, " +
                "FOREIGN KEY(`entityId`) REFERENCES `entity`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE) WITHOUT ROWID",
            "metric_rollup_1h" to
                "CREATE TABLE `metric_rollup_1h__wr` (" +
                "`metricId` INTEGER NOT NULL, `entityId` INTEGER NOT NULL, `ts` INTEGER NOT NULL, " +
                "`valueAvg` REAL NOT NULL, `valueMin` REAL NOT NULL, `valueMax` REAL NOT NULL, `sampleCount` INTEGER NOT NULL, " +
                "PRIMARY KEY(`metricId`, `entityId`, `ts`), " +
                "FOREIGN KEY(`metricId`) REFERENCES `metric_def`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE, " +
                "FOREIGN KEY(`entityId`) REFERENCES `entity`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE) WITHOUT ROWID",
            "event" to
                "CREATE TABLE `event__wr` (" +
                "`hostId` TEXT NOT NULL, `eventKey` TEXT NOT NULL, `ts` INTEGER NOT NULL, `type` TEXT NOT NULL, " +
                "`severity` TEXT NOT NULL, `message` TEXT NOT NULL, `vmMor` TEXT, `userName` TEXT NOT NULL, " +
                "PRIMARY KEY(`hostId`, `eventKey`), " +
                "FOREIGN KEY(`hostId`) REFERENCES `hosts`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE) WITHOUT ROWID",
            "task" to
                "CREATE TABLE `task__wr` (" +
                "`hostId` TEXT NOT NULL, `taskKey` TEXT NOT NULL, `ts` INTEGER NOT NULL, `description` TEXT NOT NULL, " +
                "`state` TEXT NOT NULL, `progress` INTEGER, `errorMsg` TEXT, " +
                "PRIMARY KEY(`hostId`, `taskKey`), " +
                "FOREIGN KEY(`hostId`) REFERENCES `hosts`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE) WITHOUT ROWID",
        )

        private val CREATE_WR_INDEX = mapOf(
            "metric_sample" to
                "CREATE INDEX IF NOT EXISTS `index_metric_sample_entityId` ON `metric_sample` (`entityId`)",
            "metric_rollup_5m" to
                "CREATE INDEX IF NOT EXISTS `index_metric_rollup_5m_entityId` ON `metric_rollup_5m` (`entityId`)",
            "metric_rollup_1h" to
                "CREATE INDEX IF NOT EXISTS `index_metric_rollup_1h_entityId` ON `metric_rollup_1h` (`entityId`)",
            "event" to
                "CREATE INDEX IF NOT EXISTS `index_event_hostId_ts` ON `event` (`hostId`, `ts` DESC)",
            "task" to
                "CREATE INDEX IF NOT EXISTS `index_task_hostId_ts` ON `task` (`hostId`, `ts` DESC)",
        )

        /**
         * Пересоздаёт таблицы, созданные Room без WITHOUT ROWID, сохраняя данные
         * и индексы. Room не проверяет WITHOUT ROWID при валидации схемы.
         */
        private fun ensureWithoutRowid(db: SupportSQLiteDatabase) {
            val need = WITHOUT_ROWID_TABLES.filter { table ->
                val sql = tableSql(db, table)
                sql != null && !sql.contains("WITHOUT ROWID", ignoreCase = true)
            }
            if (need.isEmpty()) return
            db.beginTransaction()
            try {
                for (table in need) {
                    db.execSQL("DROP TABLE IF EXISTS `${table}__wr`")
                    db.execSQL(CREATE_WR.getValue(table))
                    db.execSQL("INSERT INTO `${table}__wr` SELECT * FROM `$table`")
                    db.execSQL("DROP TABLE `$table`")
                    db.execSQL("ALTER TABLE `${table}__wr` RENAME TO `$table`")
                    db.execSQL(CREATE_WR_INDEX.getValue(table))
                }
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
        }

        private fun tableSql(db: SupportSQLiteDatabase, table: String): String? =
            db.query("SELECT sql FROM sqlite_master WHERE type = 'table' AND name = ?", arrayOf(table)).use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
    }
}
