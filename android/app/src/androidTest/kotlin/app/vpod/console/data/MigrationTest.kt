package app.vpod.console.data

import androidx.room.testing.MigrationTestHelper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.vpod.console.data.db.AppDatabase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Тесты миграций схемы vpod.db (Е.7, Е.9):
 * 1 -> 2: maintenance_state добавляется, данные v1 сохраняются;
 * 2 -> 3: hosts.user добавляется с дефолтом '', данные сохраняются;
 * 3 -> 4: hosts.accentColor/sortOrder (карточка хоста) и поля host.summary;
 * 4 -> 5: hosts.memorySizeBytes (ОЗУ в секции Hardware);
 * 1 -> 4 и 1 -> 5: полный путь миграций. Схемы экспортированы в app/schemas (assets androidTest).
 */
@RunWith(AndroidJUnit4::class)
class MigrationTest {
    private val testDb = "vpod-migration-test.db"

    @get:Rule
    val helper: MigrationTestHelper = MigrationTestHelper(
        InstrumentationRegistry.getInstrumentation(),
        AppDatabase::class.java,
    )

    @Test
    fun migrate1To2_createsMaintenanceStateAndKeepsData() {
        helper.createDatabase(testDb, 1).use { db ->
            db.execSQL(
                "INSERT INTO hosts (id, alias, url, pollIntervalSec, createdAt, enabled) " +
                    "VALUES ('h1', '', 'https://esxi.local', 60, 100, 1)",
            )
            db.execSQL(
                "INSERT INTO event (hostId, eventKey, ts, type, severity, message, vmMor, userName) " +
                    "VALUES ('h1', 'k1', 200, 't', 'info', 'm', NULL, 'u')",
            )
            db.execSQL(
                "INSERT INTO poll_state (hostId, lastPollAt, lastEventKey, lastPerfTs, lastInventoryAt, failCount, backoffUntil) " +
                    "VALUES ('h1', 300, 'k1', NULL, 300, 0, NULL)",
            )
        }

        helper.runMigrationsAndValidate(testDb, 2, true, AppDatabase.MIGRATION_1_2).use { db ->
            // maintenance_state создана и пуста.
            db.query("SELECT COUNT(*) FROM maintenance_state").use { c ->
                assertTrue(c.moveToFirst())
                assertEquals(0, c.getInt(0))
            }
            // Данные v1 на месте.
            db.query("SELECT url, pollIntervalSec FROM hosts WHERE id = 'h1'").use { c ->
                assertTrue(c.moveToFirst())
                assertEquals("https://esxi.local", c.getString(0))
                assertEquals(60, c.getInt(1))
            }
            db.query("SELECT message FROM event WHERE hostId = 'h1' AND eventKey = 'k1'").use { c ->
                assertTrue(c.moveToFirst())
                assertEquals("m", c.getString(0))
            }
            db.query("SELECT lastEventKey FROM poll_state WHERE hostId = 'h1'").use { c ->
                assertTrue(c.moveToFirst())
                assertEquals("k1", c.getString(0))
            }
            // Таблица v2 принимает строку (NOT NULL колонки имеют значения).
            db.execSQL(
                "INSERT INTO maintenance_state (id, lastDownsampleAt, lastRetentionAt, lastSizeCheckAt, " +
                    "dbSizeBytes, trimmedBySizeLimit, lastTrimAt) VALUES (1, NULL, NULL, NULL, NULL, 0, NULL)",
            )
            db.query("SELECT trimmedBySizeLimit FROM maintenance_state WHERE id = 1").use { c ->
                assertTrue(c.moveToFirst())
                assertEquals(0, c.getInt(0))
            }
        }
    }

    @Test
    fun migrate2To3_addsUserColumnWithDefault() {
        helper.createDatabase(testDb, 2).use { db ->
            db.execSQL(
                "INSERT INTO hosts (id, alias, url, pollIntervalSec, createdAt, enabled) " +
                    "VALUES ('h2', 'ESXi', 'https://esxi.local', 60, 100, 1)",
            )
        }

        helper.runMigrationsAndValidate(testDb, 3, true, AppDatabase.MIGRATION_2_3).use { db ->
            db.query("SELECT alias, url, user, pollIntervalSec FROM hosts WHERE id = 'h2'").use { c ->
                assertTrue(c.moveToFirst())
                assertEquals("ESXi", c.getString(0))
                assertEquals("https://esxi.local", c.getString(1))
                assertEquals("", c.getString(2))
                assertEquals(60, c.getInt(3))
            }
            // Новая колонка доступна для записи.
            db.execSQL("UPDATE hosts SET user = 'root' WHERE id = 'h2'")
            db.query("SELECT user FROM hosts WHERE id = 'h2'").use { c ->
                assertTrue(c.moveToFirst())
                assertEquals("root", c.getString(0))
            }
        }
    }

    @Test
    fun migrate1To3_fullPath() {
        helper.createDatabase(testDb, 1).use { db ->
            db.execSQL(
                "INSERT INTO hosts (id, alias, url, pollIntervalSec, createdAt, enabled) " +
                    "VALUES ('h1', '', 'https://esxi.local', 60, 100, 1)",
            )
        }

        helper.runMigrationsAndValidate(testDb, 3, true, AppDatabase.MIGRATION_1_2, AppDatabase.MIGRATION_2_3).use { db ->
            db.query("SELECT url, user FROM hosts WHERE id = 'h1'").use { c ->
                assertTrue(c.moveToFirst())
                assertEquals("https://esxi.local", c.getString(0))
                assertEquals("", c.getString(1))
            }
            db.query("SELECT COUNT(*) FROM maintenance_state").use { c ->
                assertTrue(c.moveToFirst())
                assertEquals(0, c.getInt(0))
            }
        }
    }

    /** v3 -> v4: карточка хоста (акцентный цвет, порядок) и поля host.summary. */
    @Test
    fun migrate3To4_addsCardAndSummaryColumns() {
        helper.createDatabase(testDb, 3).use { db ->
            db.execSQL(
                "INSERT INTO hosts (id, alias, url, user, pollIntervalSec, createdAt, enabled) " +
                    "VALUES ('h3', 'ESXi', 'https://esxi.local', 'root', 60, 100, 1)",
            )
        }

        helper.runMigrationsAndValidate(testDb, 4, true, AppDatabase.MIGRATION_3_4).use { db ->
            // Данные v3 на месте; новые NOT NULL колонки получают дефолты.
            db.query(
                "SELECT alias, url, user, accentColor, sortOrder FROM hosts WHERE id = 'h3'",
            ).use { c ->
                assertTrue(c.moveToFirst())
                assertEquals("ESXi", c.getString(0))
                assertEquals("https://esxi.local", c.getString(1))
                assertEquals("root", c.getString(2))
                assertEquals(-1, c.getInt(3))
                assertEquals(0, c.getInt(4))
            }
            // Nullable-колонки host.summary у существующей строки — NULL.
            db.query(
                "SELECT vendor, model, cpuModel, cpuMhz, numCpuCores, numCpuThreads, numNics, " +
                    "inMaintenanceMode FROM hosts WHERE id = 'h3'",
            ).use { c ->
                assertTrue(c.moveToFirst())
                assertTrue(c.isNull(0))
                assertTrue(c.isNull(1))
                assertTrue(c.isNull(2))
                assertTrue(c.isNull(3))
                assertTrue(c.isNull(4))
                assertTrue(c.isNull(5))
                assertTrue(c.isNull(6))
                assertTrue(c.isNull(7))
            }
            // Колонки доступны для записи (DAO setAccentColor/setSortOrder/updateSummary).
            db.execSQL(
                "UPDATE hosts SET accentColor = 5, sortOrder = 3, vendor = 'VMware, Inc.', model = 'PowerEdge R740', " +
                    "cpuModel = 'Intel Xeon', cpuMhz = 2100.0, numCpuCores = 16, numCpuThreads = 32, " +
                    "numNics = 4, inMaintenanceMode = 1 WHERE id = 'h3'",
            )
            db.query(
                "SELECT accentColor, sortOrder, vendor, model, cpuModel, cpuMhz, numCpuCores, " +
                    "numCpuThreads, numNics, inMaintenanceMode FROM hosts WHERE id = 'h3'",
            ).use { c ->
                assertTrue(c.moveToFirst())
                assertEquals(5, c.getInt(0))
                assertEquals(3, c.getInt(1))
                assertEquals("VMware, Inc.", c.getString(2))
                assertEquals("PowerEdge R740", c.getString(3))
                assertEquals("Intel Xeon", c.getString(4))
                assertEquals(2100.0, c.getDouble(5), 1e-9)
                assertEquals(16, c.getInt(6))
                assertEquals(32, c.getInt(7))
                assertEquals(4, c.getInt(8))
                assertEquals(1, c.getInt(9))
            }
        }
    }

    /** v4 -> v5: hosts.memorySizeBytes (объём ОЗУ в секции Hardware). */
    @Test
    fun migrate4To5_addsMemoryColumn() {
        helper.createDatabase(testDb, 4).use { db ->
            db.execSQL(
                "INSERT INTO hosts (id, alias, url, user, pollIntervalSec, createdAt, enabled) " +
                    "VALUES ('h4', 'ESXi', 'https://esxi.local', 'root', 60, 100, 1)",
            )
        }

        helper.runMigrationsAndValidate(testDb, 5, true, AppDatabase.MIGRATION_4_5).use { db ->
            db.query("SELECT alias, memorySizeBytes FROM hosts WHERE id = 'h4'").use { c ->
                assertTrue(c.moveToFirst())
                assertEquals("ESXi", c.getString(0))
                assertTrue(c.isNull(1))
            }
            db.execSQL("UPDATE hosts SET memorySizeBytes = 34359738368 WHERE id = 'h4'")
            db.query("SELECT memorySizeBytes FROM hosts WHERE id = 'h4'").use { c ->
                assertTrue(c.moveToFirst())
                assertEquals(34359738368L, c.getLong(0))
            }
        }
    }

    @Test
    fun migrate1To5_fullPath() {
        helper.createDatabase(testDb, 1).use { db ->
            db.execSQL(
                "INSERT INTO hosts (id, alias, url, pollIntervalSec, createdAt, enabled) " +
                    "VALUES ('h5', '', 'https://esxi.local', 60, 100, 1)",
            )
        }

        helper.runMigrationsAndValidate(
            testDb,
            5,
            true,
            AppDatabase.MIGRATION_1_2,
            AppDatabase.MIGRATION_2_3,
            AppDatabase.MIGRATION_3_4,
            AppDatabase.MIGRATION_4_5,
        ).use { db ->
            db.query("SELECT url, user, accentColor, memorySizeBytes FROM hosts WHERE id = 'h5'").use { c ->
                assertTrue(c.moveToFirst())
                assertEquals("https://esxi.local", c.getString(0))
                assertEquals("", c.getString(1))
                assertEquals(-1, c.getInt(2))
                assertTrue(c.isNull(3))
            }
        }
    }

    @Test
    fun migrate1To4_fullPath() {
        helper.createDatabase(testDb, 1).use { db ->
            db.execSQL(
                "INSERT INTO hosts (id, alias, url, pollIntervalSec, createdAt, enabled) " +
                    "VALUES ('h4', '', 'https://esxi.local', 60, 100, 1)",
            )
        }

        helper.runMigrationsAndValidate(
            testDb,
            4,
            true,
            AppDatabase.MIGRATION_1_2,
            AppDatabase.MIGRATION_2_3,
            AppDatabase.MIGRATION_3_4,
        ).use { db ->
            db.query("SELECT url, user, accentColor, sortOrder FROM hosts WHERE id = 'h4'").use { c ->
                assertTrue(c.moveToFirst())
                assertEquals("https://esxi.local", c.getString(0))
                assertEquals("", c.getString(1))
                assertEquals(-1, c.getInt(2))
                assertEquals(0, c.getInt(3))
            }
            db.query("SELECT COUNT(*) FROM maintenance_state").use { c ->
                assertTrue(c.moveToFirst())
                assertEquals(0, c.getInt(0))
            }
        }
    }
}
