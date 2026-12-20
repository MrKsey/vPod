package app.vpod.console.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.vpod.console.core.AppError
import app.vpod.console.core.CoreCallResult
import app.vpod.console.core.CoreClient
import app.vpod.console.core.CoreEnvelope
import app.vpod.console.core.ErrorCode
import app.vpod.console.core.EventDto
import app.vpod.console.data.db.AppDatabase
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Instrumented-тесты ядра сбора этапа 4 (Е.4, Е.8) с фейковым Go-ядром:
 * восстановление сессии из сохранённого пароля (vpod_secure), инвентарь раз
 * в 5 минут, инкрементальные события по курсору, быстрый опрос только ключевых
 * серий без сдвига lastPerfTs, разрыв > 30 мин → interval 300, ошибка сети не
 * стирает данные и включает backoff, пароль не попадает в audit_log.
 */
@RunWith(AndroidJUnit4::class)
class PollingEngineTest {
    private lateinit var ctx: Context
    private lateinit var db: AppDatabase
    private lateinit var repo: MonitorRepository
    private lateinit var secure: SecureStore
    private lateinit var core: FakeCore
    private lateinit var engine: PollingEngine

    private var now: Long = 1_800_000_000_000L
    private val url = "https://192.0.2.10/"
    private val hostKey = "192.0.2.10:443"
    private val hostId = "192.0.2.10:443"
    private val password = "Vpod-Engine-Test-42!"

    @Before
    fun setUp() {
        ctx = ApplicationProvider.getApplicationContext()
        db = AppDatabase.build(ctx, inMemory = true)
        repo = MonitorRepository(db, clock = { now })
        secure = SecureStore(ctx)
        secure.deletePassword(hostKey)
        core = FakeCore()
        engine = PollingEngine(repo, secure, core, clock = { now })
    }

    @After
    fun tearDown() {
        secure.deletePassword(hostKey)
        db.close()
    }

    private suspend fun newHost(): app.vpod.console.data.db.HostEntity {
        repo.ensureHost(
            hostId = hostId,
            url = url,
            tlsMode = "tofu",
            pinSha256 = "aabbccdd",
            user = "root",
        )
        return repo.getHost(hostId)!!
    }

    private fun FakeCore.callsOf(method: String) = calls.filter { it.method == method }
    private fun FakeCore.clear() = calls.clear()

    // ------------------------------------------------------ восстановление сессии

    @Test
    fun ensureSession_restoresFromSavedPasswordAndAuditsWithoutPassword() = runBlocking {
        val host = newHost()
        core.statusConnected = false
        assertTrue(secure.savePassword(hostKey, password))

        val st = engine.ensureSession(host)
        assertTrue(st.connected)
        assertTrue(st.restored)
        assertNotNull(st.info)
        assertEquals("6.7.3", st.info?.hostApiVersion)

        // session.connect вызван с сохранёнными параметрами (url, user, password, пин).
        val connect = core.callsOf("session.connect").single()
        assertEquals(hostId, connect.hostId)
        assertEquals(password, connect.args["password"]?.let { (it as JsonPrimitive).contentOrNull })
        assertEquals("root", connect.args["user"]?.let { (it as JsonPrimitive).contentOrNull })
        val tls = connect.args["tls"] as JsonObject
        assertEquals("tofu", tls["mode"]?.let { (it as JsonPrimitive).contentOrNull })
        assertEquals("aabbccdd", tls["pinSha256"]?.let { (it as JsonPrimitive).contentOrNull })

        // Хост помечен подключённым, логин сохранён в hosts (не пароль).
        val after = repo.getHost(hostId)!!
        assertEquals("root", after.user)
        assertEquals(now, after.lastConnectedAt)
        assertNull(after.lastErrorCode)

        // audit_log: факт session.connect без аргументов; пароля нет ни в одной записи.
        val audit = db.auditLogDao().recent(hostId, 100)
        val connectAudit = audit.first { it.method == "session.connect" }
        assertEquals("OK", connectAudit.resultCode)
        assertEquals("{}", connectAudit.paramsRedacted)
        assertTrue(audit.none { it.paramsRedacted.contains(password) })
    }

    @Test
    fun ensureSession_withoutPasswordDoesNotConnect() = runBlocking {
        val host = newHost()
        core.statusConnected = false
        secure.deletePassword(hostKey)

        val st = engine.ensureSession(host)
        assertFalse(st.connected)
        assertTrue(st.noPassword)
        assertTrue(core.callsOf("session.connect").isEmpty())
    }

    @Test
    fun ensureSession_authFailedSetsBackoffAndDoesNotStorePasswordInAudit() = runBlocking {
        val host = newHost()
        core.statusConnected = false
        core.connectError = AppError.Coded(ErrorCode.AUTH_FAILED, "неверный логин или пароль", "", false, null)
        assertTrue(secure.savePassword(hostKey, password))

        val st = engine.ensureSession(host)
        assertFalse(st.connected)
        assertEquals("AUTH_FAILED", st.errorCode)

        val poll = repo.getPollState(hostId)!!
        assertEquals(1, poll.failCount)
        assertEquals(now + 60_000L, poll.backoffUntil)
        assertEquals("AUTH_FAILED", repo.getHost(hostId)!!.lastErrorCode)

        val audit = db.auditLogDao().recent(hostId, 100)
        val connectAudit = audit.first { it.method == "session.connect" }
        assertEquals("AUTH_FAILED", connectAudit.resultCode)
        assertEquals("{}", connectAudit.paramsRedacted)
        assertTrue(audit.none { it.paramsRedacted.contains(password) })
    }

    // ------------------------------------------------------------- базовый опрос

    @Test
    fun poll_firstCollectsInventoryThenSkipsItWithinFiveMinutesAndUsesEventCursor() = runBlocking {
        newHost()
        core.statusConnected = true

        // 1. Первый опрос: полный инвентарь + первичный perf за час (interval 20 и 300).
        val first = engine.poll(hostId)
        assertTrue(first.ok)
        assertEquals(1, core.callsOf("host.about").size)
        assertEquals(1, core.callsOf("inventory.vms").size)
        assertEquals(1, core.callsOf("inventory.datastores").size)
        assertEquals(1, core.callsOf("inventory.network").size)
        assertEquals(1, core.callsOf("sensors.list").size)
        assertEquals(1, core.callsOf("caps.detect").size)
        assertEquals(1, core.callsOf("license.info").size)

        val events1 = core.callsOf("events.query").single()
        assertEquals(now - 24 * 3_600_000L, (events1.args["sinceMs"] as JsonPrimitive).longOrNull)

        val perfCalls1 = core.callsOf("perf.query")
        assertEquals(2, perfCalls1.size)
        assertEquals(20L, (perfCalls1[0].args["intervalSec"] as JsonPrimitive).longOrNull)
        assertEquals(300L, (perfCalls1[1].args["intervalSec"] as JsonPrimitive).longOrNull)
        assertEquals(now - 3_600_000L, (perfCalls1[0].args["startMs"] as JsonPrimitive).longOrNull)
        assertEquals(10, (perfCalls1[0].args["counters"] as JsonArray).size)

        val st1 = repo.getPollState(hostId)!!
        assertEquals(now, st1.lastInventoryAt)
        val lastPerf = st1.lastPerfTs
        assertNotNull(lastPerf)
        assertEquals(now - 20_000L, lastPerf)

        // 2. Событие в БД — курсор для инкрементального events.query.
        val eventTs = now - 60_000L
        repo.saveEvents(hostId, listOf(EventDto(key = 77, tsMs = eventTs, type = "t", severity = "info", message = "m")))
        core.clear()
        now += 60_000L

        // 3. Второй опрос через минуту: инвентаря нет, события — от курсора, perf — инкрементально.
        val second = engine.poll(hostId)
        assertTrue(second.ok)
        assertTrue("host.about не должен вызываться", core.callsOf("host.about").isEmpty())
        assertTrue(core.callsOf("inventory.vms").isEmpty())
        assertTrue(core.callsOf("inventory.datastores").isEmpty())
        assertTrue(core.callsOf("inventory.network").isEmpty())
        assertTrue(core.callsOf("sensors.list").isEmpty())
        assertTrue(core.callsOf("caps.detect").isEmpty())
        assertTrue(core.callsOf("license.info").isEmpty())

        val events2 = core.callsOf("events.query").single()
        assertEquals(eventTs - 5 * 60_000L, (events2.args["sinceMs"] as JsonPrimitive).longOrNull)

        val perf2 = core.callsOf("perf.query").single()
        assertEquals(20L, (perf2.args["intervalSec"] as JsonPrimitive).longOrNull)
        assertEquals(lastPerf!! - 60_000L, (perf2.args["startMs"] as JsonPrimitive).longOrNull)
        assertEquals(now, (perf2.args["endMs"] as JsonPrimitive).longOrNull)
        assertEquals(10, (perf2.args["counters"] as JsonArray).size)

        val st2 = repo.getPollState(hostId)!!
        assertEquals("lastInventoryAt не должен меняться без инвентаря", now - 60_000L, st2.lastInventoryAt)
        assertEquals(0, st2.failCount)
        assertEquals(now, repo.getHost(hostId)!!.lastSuccessAt)
    }

    @Test
    fun poll_fastQueriesOnlyKeyCountersAndKeepsLastPerfTs() = runBlocking {
        newHost()
        core.statusConnected = true
        assertTrue(engine.poll(hostId).ok)
        val stBefore = repo.getPollState(hostId)!!
        val lastPerfBefore = stBefore.lastPerfTs
        val inventoryBefore = stBefore.lastInventoryAt
        core.clear()
        now += 20_000L

        val fast = engine.poll(hostId, fast = true)
        assertTrue(fast.ok)

        // Только один вызов perf.query (плюс локальная проверка session.status)
        // с тремя ключевыми счётчиками за последние 60 с.
        assertEquals(1, core.callsOf("perf.query").size)
        assertTrue(core.calls.all { it.method == "session.status" || it.method == "perf.query" })
        val perf = core.callsOf("perf.query").single()
        val counters = (perf.args["counters"] as JsonArray).map { (it as JsonPrimitive).contentOrNull }
        assertEquals(
            listOf("cpu.usage.average", "mem.usage.average", "net.usage.average"),
            counters,
        )
        assertEquals(20L, (perf.args["intervalSec"] as JsonPrimitive).longOrNull)
        assertEquals(now - 60_000L, (perf.args["startMs"] as JsonPrimitive).longOrNull)
        assertEquals(now, (perf.args["endMs"] as JsonPrimitive).longOrNull)

        // lastPerfTs не сдвигается (курсор полного опроса), lastInventoryAt — тоже.
        val stAfter = repo.getPollState(hostId)!!
        assertEquals(lastPerfBefore, stAfter.lastPerfTs)
        assertEquals(inventoryBefore, stAfter.lastInventoryAt)
        // Успешный быстрый опрос обновляет свежесть.
        assertEquals(now, repo.getHost(hostId)!!.lastSuccessAt)
        assertEquals(0, stAfter.failCount)
    }

    @Test
    fun poll_collectsVmPerfAndRecentTasks() = runBlocking {
        newHost()
        core.statusConnected = true
        core.vmsJson = """{"vms":[
            {"morId":"vm-1","name":"web-01","powerState":"poweredOn","numCpu":2,"memoryMB":4096},
            {"morId":"vm-2","name":"db-01","powerState":"poweredOff","numCpu":4,"memoryMB":8192}
        ]}"""
        core.tasksJson = """{"tasks":[
            {"key":"task-1","tsMs":${now - 120_000L},"description":"Reconfigure virtual machine","state":"success","progress":100,"entityName":"web-01"},
            {"key":"task-2","tsMs":${now - 60_000L},"description":"Clone virtual machine","state":"running","progress":50,"entityName":"db-01"}
        ]}"""
        val out = engine.poll(hostId)
        assertTrue(out.ok)
        assertEquals(2, out.tasks)
        assertEquals(2, repo.tasks(hostId, 10).size)
        assertEquals("success", repo.tasks(hostId, 10).first { it.taskKey == "task-1" }.state)

        // perf.query для ВМ: только включённая vm-1 (VirtualMachine), 4 ключевые серии.
        val vmPerf = core.callsOf("perf.query").filter {
            (it.args["entityType"] as? JsonPrimitive)?.contentOrNull == EntityTypes.VIRTUAL_MACHINE
        }
        assertEquals(1, vmPerf.size)
        assertEquals("vm-1", (vmPerf[0].args["entityId"] as JsonPrimitive).contentOrNull)
        assertEquals(4, (vmPerf[0].args["counters"] as JsonArray).size)
        // Метрики ВМ сохранены в Room и читаются карточкой ВМ.
        val detail = repo.vmDetail(hostId, "vm-1")
        assertNotNull(detail)
        assertEquals("web-01", detail?.name)
        assertEquals(1.5, detail?.cpuPct!!, 1e-9)
        assertTrue(
            repo.listMetricDefs(hostId).any {
                it.entityType == EntityTypes.VIRTUAL_MACHINE && it.metricKey == "cpu.usage.average"
            },
        )

        // Повторный recentTask обновляет статус существующей задачи (REPLACE) без дублей.
        core.tasksJson = """{"tasks":[
            {"key":"task-2","tsMs":${now - 60_000L},"description":"Clone virtual machine","state":"success","progress":100,"entityName":"db-01"}
        ]}"""
        now += 60_000L
        val out2 = engine.poll(hostId)
        assertTrue(out2.ok)
        val tasks = repo.tasks(hostId, 10)
        assertEquals(2, tasks.size)
        assertEquals("success", tasks.first { it.taskKey == "task-2" }.state)
    }

    @Test
    fun poll_inventoryRefreshesAfterFiveMinutes() = runBlocking {
        newHost()
        core.statusConnected = true
        assertTrue(engine.poll(hostId).ok)
        val inv1 = repo.getPollState(hostId)!!.lastInventoryAt
        core.clear()

        now += 299_000L
        assertTrue(engine.poll(hostId).ok)
        assertTrue("через 4:59 инвентарь не нужен", core.callsOf("host.about").isEmpty())
        core.clear()

        now += 1_000L // прошло ровно 5 минут с первого инвентаря
        assertTrue(engine.poll(hostId).ok)
        assertEquals(1, core.callsOf("host.about").size)
        assertEquals(1, core.callsOf("inventory.vms").size)
        assertEquals(1, core.callsOf("caps.detect").size)
        assertEquals(now, repo.getPollState(hostId)!!.lastInventoryAt)
        assertTrue(inv1 != now)
    }

    @Test
    fun poll_gapOver30MinutesUsesFiveMinuteInterval() = runBlocking {
        newHost()
        core.statusConnected = true
        assertTrue(engine.poll(hostId).ok)
        core.clear()

        now += 31 * 60_000L
        assertTrue(engine.poll(hostId).ok)
        val perf = core.callsOf("perf.query").single()
        assertEquals(300L, (perf.args["intervalSec"] as JsonPrimitive).longOrNull)
        assertEquals(10, (perf.args["counters"] as JsonArray).size)
    }

    // ------------------------------------------------------- ошибка и офлайн-режим

    @Test
    fun poll_networkErrorKeepsDataAndBacksOff() = runBlocking {
        newHost()
        core.statusConnected = true
        assertTrue(secure.savePassword(hostKey, password))
        assertTrue(engine.poll(hostId).ok)
        val samplesBefore = db.metricSampleDao().countAll()
        val entitiesBefore = db.entityDao().list(hostId, EntityTypes.HOST_SYSTEM).size
        val eventsBefore = db.eventDao().count(hostId)
        assertTrue(samplesBefore > 0)
        assertEquals(1, entitiesBefore)

        // Сессия потеряна, сеть недоступна: session.connect падает с NETWORK_UNREACHABLE.
        core.statusConnected = false
        core.connectError = AppError.Coded(ErrorCode.NETWORK_UNREACHABLE, "нет сети", "", true, null)
        core.clear()
        now += 60_000L

        val outcome = engine.poll(hostId)
        assertFalse(outcome.ok)
        assertEquals("NETWORK_UNREACHABLE", outcome.errorCode)

        // Данные не стёрты, backoff включён (failCount=1 → 60 с).
        assertEquals(samplesBefore, db.metricSampleDao().countAll())
        assertEquals(entitiesBefore, db.entityDao().list(hostId, EntityTypes.HOST_SYSTEM).size)
        assertEquals(eventsBefore, db.eventDao().count(hostId))
        assertNotNull(repo.getHost(hostId))
        val st = repo.getPollState(hostId)!!
        assertEquals(1, st.failCount)
        assertEquals(now + 60_000L, st.backoffUntil)
        assertEquals("NETWORK_UNREACHABLE", repo.getHost(hostId)!!.lastErrorCode)

        // Возврат сети: сброс backoff — следующий опрос сразу.
        repo.clearBackoff(hostId)
        assertTrue((repo.getPollState(hostId)!!.backoffUntil ?: 0L) == 0L)
        core.statusConnected = true
        core.connectError = null
        val ok = engine.poll(hostId)
        assertTrue(ok.ok)
        assertEquals(0, repo.getPollState(hostId)!!.failCount)
    }

    // ------------------------------------------------------------ фейковое ядро

    private class FakeCore : CoreClient {
        data class Call(val method: String, val args: JsonObject, val hostId: String?)

        val calls = ArrayList<Call>()
        var statusConnected: Boolean = true
        var connectError: AppError? = null
        // Этап 7: ответы inventory.vms и tasks.recent (по умолчанию пустые).
        var vmsJson: String = "{}"
        var tasksJson: String = "{}"

        override suspend fun call(
            method: String,
            args: JsonObject,
            hostId: String?,
            timeoutSec: Int?,
            opId: String?,
        ): CoreCallResult {
            calls.add(Call(method, args, hostId))
            return when (method) {
                "session.status" -> result(buildJsonObject { put("connected", statusConnected) })
                "session.connect" -> {
                    connectError?.let { throw it }
                    result(
                        buildJsonObject {
                            put("hostApiVersion", "6.7.3")
                            put("productVersion", "6.7.0")
                            put("build", "17167734")
                            put("role", "Administrator")
                        },
                    )
                }
                "host.about" -> result(
                    buildJsonObject {
                        put("name", "esxi-test")
                        put("version", "6.7.0")
                        put("build", "17167734")
                        put("apiVersion", "6.7.3")
                        put("productLineId", "embeddedEsx")
                        put("osType", "vmkernel")
                        put("morId", "ha-host")
                    },
                )
                "inventory.vms" -> result(CoreEnvelope.json.parseToJsonElement(vmsJson).jsonObject)
                "tasks.recent" -> result(CoreEnvelope.json.parseToJsonElement(tasksJson).jsonObject)
                "perf.query" -> {
                    val endMs = (args["endMs"] as? JsonPrimitive)?.longOrNull ?: 0L
                    val counters = (args["counters"] as? JsonArray)
                        ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
                        ?: emptyList()
                    val series = counters.map { c ->
                        buildJsonObject {
                            put("counter", c)
                            put("unit", "percent")
                            put(
                                "points",
                                JsonArray(
                                    listOf(
                                        JsonArray(
                                            listOf(
                                                JsonPrimitive(endMs - 20_000L),
                                                JsonPrimitive(1.5),
                                            ),
                                        ),
                                    ),
                                ),
                            )
                        }
                    }
                    result(buildJsonObject { put("series", JsonArray(series)) })
                }
                else -> result(JsonObject(emptyMap()))
            }
        }

        private fun result(data: JsonObject): CoreCallResult =
            CoreCallResult(data = data, warnings = emptyList(), meta = null, raw = data.toString())
    }
}
