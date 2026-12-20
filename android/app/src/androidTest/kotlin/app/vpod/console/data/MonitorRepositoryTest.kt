package app.vpod.console.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.vpod.console.core.CapsDto
import app.vpod.console.core.DatastoreDto
import app.vpod.console.core.EventDto
import app.vpod.console.core.HostAboutDto
import app.vpod.console.core.NetworkResultDto
import app.vpod.console.core.PerfQueryResultDto
import app.vpod.console.core.PnicDto
import app.vpod.console.core.SensorDto
import app.vpod.console.core.SeriesDto
import app.vpod.console.core.VmDto
import app.vpod.console.core.VnicDto
import app.vpod.console.core.VswitchDto
import app.vpod.console.data.db.AlertEventEntity
import app.vpod.console.data.db.AlertRuleEntity
import app.vpod.console.data.db.AppDatabase
import app.vpod.console.data.db.AuditLogEntity
import app.vpod.console.data.db.EntityEntity
import app.vpod.console.data.db.EventEntity
import app.vpod.console.data.db.MetricDefEntity
import app.vpod.console.data.db.MetricSampleEntity
import app.vpod.console.data.db.RawPayloadEntity
import app.vpod.console.data.db.TaskEntity
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Instrumented-тесты хранилища этапа 3 (Приложение Е): даунсэмплинг на синтетике
 * с пропусками, ретеншен батчами, каскадное удаление хоста, дедупликация справочников,
 * выборка графиков raw/5m/1h.
 */
@RunWith(AndroidJUnit4::class)
class MonitorRepositoryTest {
    private lateinit var db: AppDatabase
    private lateinit var repo: MonitorRepository
    private var now: Long = 1_800_000_000_000L

    @Before
    fun setUp() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        db = AppDatabase.build(ctx, inMemory = true)
        repo = MonitorRepository(db, clock = { now })
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun points(vararg pts: Pair<Long, Double>): List<List<JsonPrimitive>> =
        pts.map { listOf(JsonPrimitive(it.first), JsonPrimitive(it.second)) }

    // ---------------------------------------------------------- даунсэмплинг

    @Test
    fun downsample5mAnd1h_weightedAverageWithGaps() = runBlocking {
        val hostId = "h-downsample"
        repo.ensureHost(hostId, "https://esxi.local", tlsMode = "tofu", pinSha256 = "aa")
        val hourStart = (now / 3_600_000L) * 3_600_000L
        // Начало часа, который целиком старше cutoff1h (now - 1 ч) и cutoff5m (now - 5 мин).
        val base = hourStart - 2 * 3_600_000L

        // Бакет 1 (base): 10, 20, 30, 40 (4 точки с шагом 20 с).
        // Пропуск 4 минуты (точки 140..340 с отсутствуют).
        // Бакет 2 (base + 300 000): 50, 60 (2 точки).
        val pts = arrayOf(
            base + 60_000L to 10.0,
            base + 80_000L to 20.0,
            base + 100_000L to 30.0,
            base + 120_000L to 40.0,
            base + 360_000L to 50.0,
            base + 380_000L to 60.0,
        )
        val dto = PerfQueryResultDto(
            series = listOf(
                SeriesDto(counter = "cpu.usage.average", unit = "percent", points = points(*pts)),
            ),
        )
        repo.savePerf(hostId, EntityTypes.HOST_SYSTEM, "ha-host", "esxi", dto, now = base)

        val res = repo.downsample(now)
        assertEquals(2L, res.rollup5mRows)
        assertEquals(1L, res.rollup1hRows)

        val def = repo.listMetricDefs(hostId).single { it.metricKey == "cpu.usage.average" }
        val entity = db.entityDao().list(hostId, EntityTypes.HOST_SYSTEM).single()

        // 5m, бакет 1: AVG=25, MIN=10, MAX=40, COUNT=4.
        val b1 = db.rollupDao().get5m(def.id, entity.id, base)
        assertNotNull(b1)
        val v1 = b1!!
        assertEquals(25.0, v1.valueAvg, 1e-9)
        assertEquals(10.0, v1.valueMin, 1e-9)
        assertEquals(40.0, v1.valueMax, 1e-9)
        assertEquals(4, v1.sampleCount)

        // 5m, бакет 2: AVG=55, MIN=50, MAX=60, COUNT=2.
        val b2 = db.rollupDao().get5m(def.id, entity.id, base + 300_000L)
        assertNotNull(b2)
        val v2 = b2!!
        assertEquals(55.0, v2.valueAvg, 1e-9)
        assertEquals(50.0, v2.valueMin, 1e-9)
        assertEquals(60.0, v2.valueMax, 1e-9)
        assertEquals(2, v2.sampleCount)

        // 1h: взвешенное среднее (25×4 + 55×2) / 6 = 210 / 6 = 35.0 (ручной расчёт).
        val h = db.rollupDao().get1h(def.id, entity.id, base)
        assertNotNull(h)
        val vh = h!!
        assertEquals((25.0 * 4 + 55.0 * 2) / 6.0, vh.valueAvg, 1e-9)
        assertEquals(35.0, vh.valueAvg, 1e-9)
        assertEquals(10.0, vh.valueMin, 1e-9)
        assertEquals(60.0, vh.valueMax, 1e-9)
        assertEquals(6, vh.sampleCount)

        // Повторный запуск идемпотентен (INSERT OR REPLACE): строк столько же.
        val res2 = repo.downsample(now + 60_000L)
        assertEquals(2L, res2.rollup5mRows)
        assertEquals(1L, res2.rollup1hRows)
        assertEquals(6L, db.metricSampleDao().countAll())

        // Свежий сэмпл (моложе 5 минут) в 5m не попадает до закрытия бакета.
        val freshTs = now - 60_000L
        val fresh = PerfQueryResultDto(
            series = listOf(
                SeriesDto(
                    counter = "cpu.usage.average",
                    unit = "percent",
                    points = points(freshTs to 99.0),
                ),
            ),
        )
        repo.savePerf(hostId, EntityTypes.HOST_SYSTEM, "ha-host", "esxi", fresh, now = now)
        val res3 = repo.downsample(now)
        assertEquals(2L, res3.rollup5mRows)
        assertEquals(1L, res3.rollup1hRows)
    }

    // -------------------------------------------------------------- ретеншен

    @Test
    fun retentionDeletesOldRowsInBatchesAndKeepsFresh() = runBlocking {
        val hostId = "h-retention"
        repo.ensureHost(hostId, "https://esxi.local")
        val defId = db.metricDefDao().insertIgnore(
            MetricDefEntity(
                hostId = hostId,
                entityType = EntityTypes.HOST_SYSTEM,
                metricKey = "m.raw",
                unit = "",
                firstSeenAt = 1,
                lastSeenAt = 1,
            ),
        )
        val entityId = db.entityDao().insertIgnore(
            EntityEntity(
                hostId = hostId,
                entityType = EntityTypes.HOST_SYSTEM,
                morId = "ha-host",
                name = "host",
                lastSeenAt = 1,
            ),
        )

        // 6000 старых raw-сэмплов (больше одного батча 5000) + 2 свежих.
        val oldTs = now - 100 * MonitorPolicy.HOUR_MS
        val freshTs = now - MonitorPolicy.HOUR_MS
        val rows = ArrayList<MetricSampleEntity>(6002)
        for (i in 0 until 6000) rows.add(MetricSampleEntity(defId, entityId, oldTs + i * 1000L, i.toDouble()))
        rows.add(MetricSampleEntity(defId, entityId, freshTs, 1.0))
        rows.add(MetricSampleEntity(defId, entityId, freshTs + 20_000L, 2.0))
        rows.chunked(500).forEach { db.metricSampleDao().insertAll(it) }
        assertEquals(6002L, db.metricSampleDao().countAll())

        // Старые и новые записи в остальных таблицах истории.
        val day = MonitorPolicy.DAY_MS
        db.eventDao().insertAll(
            listOf(
                EventEntity(hostId, "old", now - 40 * day, "t", "info", "old", null, "u"),
                EventEntity(hostId, "new", now - day, "t", "info", "new", null, "u"),
            ),
        )
        db.taskDao().insertAll(
            listOf(
                TaskEntity(hostId, "old", now - 40 * day, "d", "success", null, null),
                TaskEntity(hostId, "new", now - day, "d", "success", null, null),
            ),
        )
        db.auditLogDao().insert(
            AuditLogEntity(
                hostId = hostId,
                ts = now - 100 * day,
                channel = "wsapi",
                method = "old",
                paramsRedacted = "{}",
                resultCode = "OK",
                durationMs = 1,
                exitCode = null,
                outputTail = null,
            ),
        )
        db.auditLogDao().insert(
            AuditLogEntity(
                hostId = hostId,
                ts = now - day,
                channel = "wsapi",
                method = "new",
                paramsRedacted = "{}",
                resultCode = "OK",
                durationMs = 1,
                exitCode = null,
                outputTail = null,
            ),
        )
        db.rawPayloadDao().insert(RawPayloadEntity(hostId = hostId, ts = now - 10 * day, method = "old", json = "{}"))
        db.rawPayloadDao().insert(RawPayloadEntity(hostId = hostId, ts = now - day, method = "new", json = "{}"))

        val res = repo.applyRetention(now)
        // 6000 старых raw + 4 старых истории (event, task, audit, raw_payload).
        assertEquals(6004, res.deletedRows)
        assertEquals(2L, db.metricSampleDao().countAll())
        assertEquals(1, db.eventDao().count(hostId))
        assertEquals("new", db.eventDao().recent(hostId, 10).single().eventKey)
        assertEquals(1, db.taskDao().count(hostId))
        assertEquals(1, db.auditLogDao().count(hostId))
        assertEquals(1, db.rawPayloadDao().count(hostId))

        // Метка времени ретеншена сохранена.
        val m = db.maintenanceDao().get()
        assertEquals(now, m?.lastRetentionAt)
    }

    // ------------------------------------------------- каскадное удаление

    @Test
    fun deleteHostCascadesAllTables() = runBlocking {
        val hostId = "h-cascade"
        repo.ensureHost(hostId, "https://esxi.local", tlsMode = "tofu", pinSha256 = "bb")
        repo.saveHostAbout(
            hostId,
            HostAboutDto(
                name = "esxi",
                version = "6.7.3",
                build = "123",
                apiVersion = "6.7.3",
                morId = "ha-host",
            ),
            now,
        )
        repo.saveVms(hostId, listOf(VmDto(morId = "vm-1", name = "vm1", powerState = "poweredOn")), now)
        repo.saveDatastores(
            hostId,
            listOf(
                DatastoreDto(
                    morId = "ds-1",
                    name = "ds1",
                    type = "VMFS",
                    capacityBytes = 100,
                    freeBytes = 50,
                    accessible = true,
                ),
            ),
            now,
        )
        repo.saveNetwork(
            hostId,
            NetworkResultDto(
                pnic = listOf(PnicDto(device = "vmnic0")),
                vnic = listOf(VnicDto(device = "vmk0")),
                vswitch = listOf(VswitchDto(name = "vSwitch0")),
            ),
            now,
        )
        repo.saveSensors(
            hostId,
            listOf(SensorDto(id = "1", name = "temp", sensorType = "temperature", value = 40.0, unit = "C", status = "ok")),
            now,
        )
        val perf = PerfQueryResultDto(
            series = listOf(
                SeriesDto(
                    counter = "cpu.usage.average",
                    unit = "percent",
                    points = points((now - 7_200_000L) to 1.0),
                ),
            ),
        )
        repo.savePerf(hostId, EntityTypes.HOST_SYSTEM, "ha-host", "esxi", perf, now)
        repo.saveEvents(
            hostId,
            listOf(EventDto(key = 1, tsMs = now - 1000, type = "t", severity = "info", message = "m")),
            now,
        )
        repo.saveCaps(hostId, CapsDto(apiVersion = "6.7.3", role = "Administrator", canWrite = true), null, now)
        repo.appendAudit(hostId, "wsapi", "host.about", "{}", "OK", 5, ts = now)
        db.taskDao().insertAll(listOf(TaskEntity(hostId, "t1", now, "d", "success", null, null)))
        db.rawPayloadDao().insert(RawPayloadEntity(hostId = hostId, ts = now, method = "m", json = "{}"))
        val ruleId = db.alertRuleDao().insert(
            AlertRuleEntity(
                hostId = hostId,
                entityType = EntityTypes.HOST_SYSTEM,
                metricKey = "cpu.usage.average",
                comparator = ">",
                threshold = 90.0,
                durationSec = 60,
                severity = "warning",
                createdAt = now,
            ),
        )
        val entId = db.entityDao().findId(hostId, EntityTypes.HOST_SYSTEM, "ha-host")!!
        db.alertEventDao().insert(
            AlertEventEntity(
                ruleId = ruleId,
                hostId = hostId,
                entityId = entId,
                startedAt = now,
                resolvedAt = null,
                peakValue = 95.0,
                state = "firing",
            ),
        )
        repo.downsample(now)

        // До удаления все таблицы хоста непусты.
        val before = repo.debugStats(hostId).tables.associate { it.table to it.rows }
        for (t in listOf(
            "hosts", "host_capabilities", "metric_def", "entity", "vm_snapshot",
            "datastore_snapshot", "network_snapshot", "sensor_snapshot", "metric_sample",
            "metric_rollup_5m", "metric_rollup_1h", "event", "task", "alert_rule",
            "alert_event", "audit_log", "poll_state", "raw_payload",
        )) {
            assertTrue("до удаления $t пуста", (before[t] ?: 0L) > 0L)
        }

        repo.deleteHost(hostId)

        val after = repo.debugStats(hostId).tables
        for (t in after) {
            if (t.table == "maintenance_state") continue
            assertEquals("после deleteHost таблица ${t.table} должна быть пуста", 0L, t.rows)
        }
        // maintenance_state не привязана к хосту.
        assertEquals(1L, after.single { it.table == "maintenance_state" }.rows)
    }

    // ----------------------------------------------------- дедупликация

    @Test
    fun dictionariesAreDeduplicated() = runBlocking {
        val hostId = "h-dedup"
        repo.ensureHost(hostId, "https://esxi.local")
        repo.saveHostAbout(
            hostId,
            HostAboutDto(name = "esxi", version = "6.7.3", apiVersion = "6.7.3", morId = "ha-host"),
            now,
        )
        val vm = VmDto(morId = "vm-1", name = "vm1", powerState = "poweredOn", numCpu = 2, memoryMB = 1024)
        repo.saveVms(hostId, listOf(vm, vm), now)
        repo.saveVms(hostId, listOf(vm), now + 60_000L)

        val perf = PerfQueryResultDto(
            series = listOf(
                SeriesDto(
                    counter = "cpu.usage.average",
                    unit = "percent",
                    points = points((now - 600_000L) to 5.0),
                ),
            ),
            missing = listOf(app.vpod.console.core.MissingDto("disk.usage.average", "not supported")),
        )
        repo.savePerf(hostId, EntityTypes.HOST_SYSTEM, "ha-host", "esxi", perf, now)
        repo.savePerf(hostId, EntityTypes.HOST_SYSTEM, "ha-host", "esxi", perf, now + 60_000L)

        assertEquals(1, db.entityDao().list(hostId, EntityTypes.VIRTUAL_MACHINE).size)
        assertEquals(1, db.entityDao().list(hostId, EntityTypes.HOST_SYSTEM).size)
        // cpu.usage.average (доступна) + disk.usage.average (missing) — без дублей.
        assertEquals(2, db.metricDefDao().list(hostId).size)
        assertEquals(1, db.metricDefDao().list(hostId).count { d -> d.metricKey == "cpu.usage.average" })
        assertEquals(1L, db.metricSampleDao().countAll())
        // host.about дважды не создал второй HostSystem.
        assertEquals(2, db.entityDao().count(hostId))
    }

    // ------------------------------------------------------- querySeries

    @Test
    fun querySeriesChoosesResolutionDetectsGapsAndAggregates() = runBlocking {
        val hostId = "h-series"
        repo.ensureHost(hostId, "https://esxi.local")
        val hourStart = (now / 3_600_000L) * 3_600_000L
        val base = hourStart - 5 * 3_600_000L

        // cpu.usage.average: 30 минут с шагом 60 с, пропуск минут 10..14 (5 точек).
        val cpuPts = ArrayList<Pair<Long, Double>>()
        for (i in 0 until 30) {
            if (i in 10..14) continue
            cpuPts.add(base + i * 60_000L to i.toDouble())
        }
        // mem.usage.average: ровные 30 минут без пропусков.
        val memPts = (0 until 30).map { base + it * 60_000L to (50.0 + it) }

        val perf = PerfQueryResultDto(
            series = listOf(
                SeriesDto(counter = "cpu.usage.average", unit = "percent", points = points(*cpuPts.toTypedArray())),
                SeriesDto(counter = "mem.usage.average", unit = "percent", points = points(*memPts.toTypedArray())),
            ),
        )
        repo.savePerf(hostId, EntityTypes.HOST_SYSTEM, "ha-host", "esxi", perf, now = base)

        // 1 ч -> raw: 25 точек (30 минут минус 5 пропущенных), пропуск виден.
        val from1h = base
        val to1h = base + 3_600_000L
        val r1 = repo.querySeries(hostId, EntityTypes.HOST_SYSTEM, "ha-host", "cpu.usage.average", from1h, to1h)
        assertEquals("raw", r1.resolution)
        assertEquals(25, r1.rawPoints)
        assertEquals(25, r1.points.size)
        assertTrue(r1.hasGaps)

        // Ровный ряд: диапазон совпадает с точками -> пропусков нет.
        val rMem = repo.querySeries(
            hostId,
            EntityTypes.HOST_SYSTEM,
            "ha-host",
            "mem.usage.average",
            base,
            base + 29 * 60_000L,
        )
        assertEquals("raw", rMem.resolution)
        assertEquals(30, rMem.points.size)
        assertFalse(rMem.hasGaps)

        // Прореживание до 2 точек при maxPoints=2 (агрегация вне UI-потока).
        val rSmall = repo.querySeries(
            hostId,
            EntityTypes.HOST_SYSTEM,
            "ha-host",
            "cpu.usage.average",
            base,
            base + 30 * 60_000L,
            maxPoints = 2,
        )
        assertEquals(2, rSmall.points.size)
        assertEquals(25, rSmall.rawPoints)

        // 24 ч -> 5m после даунсэмплинга: 5 бакетов (один пропущен) -> hasGaps.
        repo.downsample(now)
        val r24 = repo.querySeries(
            hostId,
            EntityTypes.HOST_SYSTEM,
            "ha-host",
            "cpu.usage.average",
            now - 24 * 3_600_000L,
            now,
        )
        assertEquals("5m", r24.resolution)
        assertEquals(5, r24.points.size)
        assertTrue(r24.hasGaps)

        // Больше 14 дней -> 1h.
        val rLong = repo.querySeries(
            hostId,
            EntityTypes.HOST_SYSTEM,
            "ha-host",
            "cpu.usage.average",
            now - 30 * MonitorPolicy.DAY_MS,
            now,
        )
        assertEquals("1h", rLong.resolution)
        assertEquals(1, rLong.points.size)
        // 5m-бакеты: avg 2, 7, 17, 22, 27 по 5 сэмплов -> взвешенное 1h = 375 / 25 = 15.0.
        assertEquals(15.0, rLong.points.single().value, 1e-9)
    }

    @Test
    fun querySeries5mEvenSeriesHasNoGaps() = runBlocking {
        val hostId = "h-series-5m"
        repo.ensureHost(hostId, "https://esxi.local")
        val hourStart = (now / 3_600_000L) * 3_600_000L
        // 144 пятиминутных бакета (~12 часов), по одной raw-точке на бакет.
        val base = hourStart - 13 * 3_600_000L
        val count = 144
        val all = (0 until count).map { k -> base + k * 300_000L + 60_000L to k.toDouble() }
        val dto = PerfQueryResultDto(
            series = listOf(
                SeriesDto(
                    counter = "cpu.usage.average",
                    unit = "percent",
                    points = points(*all.toTypedArray()),
                ),
            ),
        )
        repo.savePerf(hostId, EntityTypes.HOST_SYSTEM, "ha-host", "esxi", dto, now = base)
        repo.downsample(now)

        val from = base
        val to = base + (count - 1) * 300_000L
        val r = repo.querySeries(hostId, EntityTypes.HOST_SYSTEM, "ha-host", "cpu.usage.average", from, to)
        assertEquals("5m", r.resolution)
        assertEquals(count, r.points.size)
        assertEquals(count, r.rawPoints)
        assertFalse(r.hasGaps)

        // Убираем один 5-минутный бакет -> разрыв 2 × 300 000 мс, hasGaps = true.
        val metricId = db.metricDefDao().findId(hostId, EntityTypes.HOST_SYSTEM, "cpu.usage.average")!!
        val entityId = db.entityDao().findId(hostId, EntityTypes.HOST_SYSTEM, "ha-host")!!
        // Пересобираем 5m без бакета k=72: удаляем бакет напрямую.
        db.openHelper.writableDatabase.execSQL(
            "DELETE FROM metric_rollup_5m WHERE metricId = $metricId AND entityId = $entityId AND ts = ${base + 72 * 300_000L}",
        )
        val rGap = repo.querySeries(hostId, EntityTypes.HOST_SYSTEM, "ha-host", "cpu.usage.average", from, to)
        assertEquals(count - 1, rGap.points.size)
        assertTrue(rGap.hasGaps)
    }

    // ------------------------------------------------------ экспорт и сводка

    @Test
    fun exportJsonAndCsvAndSummary() = runBlocking {
        val hostId = "h-export"
        repo.ensureHost(hostId, "https://esxi.local", tlsMode = "tofu", pinSha256 = "cc")
        repo.saveHostAbout(
            hostId,
            HostAboutDto(name = "esxi", version = "6.7.3", build = "123", apiVersion = "6.7.3", morId = "ha-host"),
            now,
        )
        val perf = PerfQueryResultDto(
            series = listOf(
                SeriesDto(
                    counter = "cpu.usage.average",
                    unit = "percent",
                    points = points((now - 600_000L) to 12.5),
                ),
            ),
        )
        repo.savePerf(hostId, EntityTypes.HOST_SYSTEM, "ha-host", "esxi", perf, now)
        repo.markPollSuccess(hostId, now)
        repo.downsample(now)

        val dir = java.io.File(
            ApplicationProvider.getApplicationContext<Context>().cacheDir,
            "export-test",
        )
        dir.mkdirs()
        val json = repo.exportJson(hostId, now - 24 * 3_600_000L, now, dir)
        assertEquals("json", json.format)
        assertTrue(json.rows > 0)
        val jsonText = json.file.readText()
        assertTrue(jsonText.contains("\"formatVersion\":1"))
        assertTrue(jsonText.contains("\"metricKey\":\"cpu.usage.average\""))
        // Пароль в БД не хранится и в экспорт не попадает.
        assertFalse(jsonText.contains("password"))

        val csv = repo.exportCsv(hostId, now - 24 * 3_600_000L, now, dir)
        assertEquals("csv", csv.format)
        val csvText = csv.file.readText()
        assertTrue(csvText.contains("# formatVersion=1"))
        assertTrue(csvText.contains("source,metricKey,entityType,morId,entityName,unit,ts,value"))
        assertTrue(csvText.contains("raw,cpu.usage.average,HostSystem,ha-host,esxi,percent"))

        val s = repo.summary(hostId)
        assertEquals(hostId, s.hostId)
        assertEquals("6.7.3", s.productVersion)
        assertEquals(0, s.vms) // ВМ не сохранялись
        assertEquals(1L, s.samples)
        assertEquals(1L, s.series)
        assertEquals(now, s.lastSuccessAt)
        assertFalse(s.stale)
        assertTrue(s.dbSizeBytes > 0)
        assertEquals(now, s.lastDownsampleAt)

        // Свежесть: сдвиг часов на 3×интервал + 1 мс -> устарело.
        now += 3 * 60_000L + 1
        assertTrue(repo.summary(hostId).stale)
    }
}
