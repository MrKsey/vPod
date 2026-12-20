package app.vpod.console.data

import app.vpod.console.core.AppError
import app.vpod.console.core.CapsDto
import app.vpod.console.core.ConnectResultDto
import app.vpod.console.core.CoreCallResult
import app.vpod.console.core.CoreClient
import app.vpod.console.core.CoreEnvelope
import app.vpod.console.core.DatastoresResultDto
import app.vpod.console.core.ErrorCode
import app.vpod.console.core.EventsResultDto
import app.vpod.console.core.HostAboutDto
import app.vpod.console.core.HostSummaryDto
import app.vpod.console.core.LicenseInfoDto
import app.vpod.console.core.NetworkResultDto
import app.vpod.console.core.PerfQueryResultDto
import app.vpod.console.core.SensorsResultDto
import app.vpod.console.core.TasksResultDto
import app.vpod.console.core.VmsResultDto
import app.vpod.console.core.VpodCoreClient
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.put

/**
 * Сбор данных с хоста (Е.4) и сохранение в Room через [MonitorRepository].
 *
 * Порядок: host.about → host.summary → inventory.vms → inventory.datastores →
 * inventory.network → sensors.list → events.query → tasks.recent → perf.query
 * (HostSystem, ключевые счётчики; первично за час с interval 20 и 300,
 * инкрементально startMs = lastPerfTs, при разрыве > 30 мин — interval 300) →
 * perf.query для включённых ВМ (VirtualMachine, ключевые серии CPU/RAM/диск/сеть,
 * этап 7) → caps.detect + license.info → poll_state (lastPerfTs/lastInventoryAt)
 * → downsample.
 *
 * Каждый вызов ядра пишется в audit_log (без паролей). Ошибка опроса не
 * стирает данные: lastErrorCode и backoffUntil обновляются в poll_state.
 */
class Collector(
    private val repo: MonitorRepository,
    private val core: CoreClient = VpodCoreClient,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    data class Outcome(
        val ok: Boolean,
        val hostId: String,
        val collectedAtMs: Long,
        val warnings: Map<String, List<String>> = emptyMap(),
        val errorCode: String? = null,
        val errorMessage: String? = null,
        val hostMorId: String = "",
        val vms: Int = 0,
        val datastores: Int = 0,
        val events: Int = 0,
        val tasks: Int = 0,
        val sensors: Int = 0,
        val perfSeries: Int = 0,
        val perfSamples: Int = 0,
        val perfMissing: List<String> = emptyList(),
        val raw: JsonObject = JsonObject(emptyMap()),
    )

    companion object {
        val KEY_COUNTERS = listOf(
            "cpu.usage.average",
            "mem.usage.average",
            "disk.usage.average",
            "net.usage.average",
            "net.received.average",
            "net.transmitted.average",
            "disk.maxTotalLatency.latest",
            "sys.uptime.latest",
        )

        /** Ключевые серии для быстрого 20-секундного опроса (Е.4). */
        val FAST_COUNTERS = MonitorPolicy.FAST_COUNTERS

        /** Серии ВМ для карточки и графиков (этап 7; rx/tx — график Network). */
        val VM_COUNTERS = listOf(
            "cpu.usage.average",
            "mem.usage.average",
            "disk.usage.average",
            "net.usage.average",
            "net.received.average",
            "net.transmitted.average",
        )

        const val TASKS_LIMIT = 20
        const val PERF_INTERVAL_SEC = 20
        const val PERF_INTERVAL_FALLBACK_SEC = 300
        const val PERF_PRIMARY_WINDOW_MS = 3_600_000L
        const val PERF_GAP_MS = 30L * 60 * 1000
        const val PERF_OVERLAP_MS = 60_000L
        const val EVENTS_WINDOW_MS = 24L * 3600 * 1000
        const val EVENTS_LIMIT = 100

        /** Ошибки, при которых сбор прерывается (сессия/сеть/TLS/отмена). */
        val FATAL_CODES = setOf(
            ErrorCode.SESSION_EXPIRED,
            ErrorCode.AUTH_FAILED,
            ErrorCode.AUTH_LOCKED,
            ErrorCode.NETWORK_UNREACHABLE,
            ErrorCode.TIMEOUT,
            ErrorCode.CANCELLED,
            ErrorCode.TLS_HANDSHAKE,
            ErrorCode.TLS_UNTRUSTED,
            ErrorCode.TLS_PIN_MISMATCH,
        )

        fun isFatal(e: AppError): Boolean = FATAL_CODES.contains(e.code)

        /** Параметры вызова для audit_log: пароль всегда заменяется на ***. */
        fun redactArgs(args: JsonObject): JsonObject = buildJsonObject {
            for ((k, v) in args) {
                if (k.equals("password", ignoreCase = true) || k.equals("pass", ignoreCase = true)) {
                    put(k, "***")
                } else {
                    put(k, v)
                }
            }
        }
    }

    /**
     * @param incremental true — периодический опрос: инвентарь раз в 5 минут (Е.4),
     *        события инкрементально по последнему событию, perf startMs = lastPerfTs;
     *        false — полный сбор (кнопка «Собрать»/первичное подключение): весь
     *        инвентарь и perf за час (interval 20 и 300).
     */
    suspend fun collect(
        hostId: String,
        incremental: Boolean = false,
    ): Outcome {
        val started = clock()
        val warnings = LinkedHashMap<String, MutableList<String>>()
        val methods = LinkedHashMap<String, JsonElement>()
        var vmsSaved = 0
        var dsSaved = 0
        var eventsSaved = 0
        var tasksSaved = 0
        var sensorsSaved = 0
        var perfSeries = 0
        var perfSamples = 0
        var perfMissing: List<String> = emptyList()
        var hostMor = ""
        var hostName = ""
        var lastPerfTs = 0L
        // Инвентарь: в полном сборе всегда, в инкрементальном — раз в 5 минут (Е.4).
        val pollBefore = runCatching { repo.getPollState(hostId) }.getOrNull()
        val doInventory = !incremental || MonitorPolicy.isInventoryDue(started, pollBefore?.lastInventoryAt)

        fun addWarnings(method: String, list: List<String>) {
            if (list.isNotEmpty()) warnings.getOrPut(method) { ArrayList() }.addAll(list)
        }

        suspend fun call(method: String, args: JsonObject, timeoutSec: Int? = null): CoreCallResult {
            val t0 = System.nanoTime()
            try {
                val res = core.call(method, args, hostId, timeoutSec)
                val dur = (System.nanoTime() - t0) / 1_000_000
                repo.appendAudit(hostId, "wsapi", method, redactArgs(args).toString(), "OK", dur)
                addWarnings(method, res.warnings)
                return res
            } catch (e: CancellationException) {
                throw e
            } catch (e: AppError) {
                val dur = (System.nanoTime() - t0) / 1_000_000
                repo.appendAudit(hostId, "wsapi", method, redactArgs(args).toString(), e.code.wire, dur)
                throw e
            }
        }

        suspend fun fail(e: AppError, now: Long): Outcome {
            repo.markPollFailure(hostId, e.code.wire, now)
            return Outcome(
                ok = false,
                hostId = hostId,
                collectedAtMs = now,
                warnings = warnings.mapValues { it.value.toList() },
                errorCode = e.code.wire,
                errorMessage = e.message,
                raw = buildRaw(now, hostId, methods, warnings),
            )
        }

        suspend fun failInternal(e: Exception, now: Long): Outcome {
            repo.markPollFailure(hostId, ErrorCode.INTERNAL.wire, now)
            return Outcome(
                ok = false,
                hostId = hostId,
                collectedAtMs = now,
                warnings = warnings.mapValues { it.value.toList() },
                errorCode = ErrorCode.INTERNAL.wire,
                errorMessage = e.message ?: "internal error",
                raw = buildRaw(now, hostId, methods, warnings),
            )
        }

        fun hostArgs() = buildJsonObject { put("hostId", hostId) }

        // 1. host.about: в инкрементальном режиме — только при обновлении инвентаря
        // или если MoRef хоста ещё не сохранён (иначе берём из entity).
        val knownMor = if (doInventory) null else runCatching { repo.hostSystemMor(hostId) }.getOrNull()
        if (knownMor == null) {
            try {
                val res = call("host.about", hostArgs(), 30)
                val about = CoreEnvelope.json.decodeFromJsonElement(HostAboutDto.serializer(), res.data)
                methods["host.about"] = res.data
                repo.saveHostAbout(hostId, about, started)
                hostMor = about.morId.ifEmpty { "host" }
                hostName = about.name.ifEmpty { hostMor }
            } catch (e: CancellationException) {
                throw e
            } catch (e: AppError) {
                return fail(e, clock())
            } catch (e: Exception) {
                return failInternal(e, clock())
            }
        } else {
            hostMor = knownMor
            hostName = knownMor
        }

        if (doInventory) {
            // 2. host.summary — необязательный; hardware и inMaintenanceMode сохраняются в hosts.
            try {
                val res = call("host.summary", hostArgs(), 60)
                methods["host.summary"] = res.data
                runCatching {
                    val summary = CoreEnvelope.json.decodeFromJsonElement(HostSummaryDto.serializer(), res.data)
                    repo.saveHostSummary(hostId, summary, clock())
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: AppError) {
                if (isFatal(e)) return fail(e, clock())
                warnings.getOrPut("host.summary") { ArrayList() }.add("${e.code.wire}: ${e.message}")
            }

            // 3. inventory.vms
            try {
                val args = buildJsonObject {
                    put("hostId", hostId)
                    put("includeConfig", false)
                }
                val res = call("inventory.vms", args, 60)
                val dto = CoreEnvelope.json.decodeFromJsonElement(VmsResultDto.serializer(), res.data)
                repo.saveVms(hostId, dto.vms, clock())
                vmsSaved = dto.vms.size
                methods["inventory.vms"] = res.data
            } catch (e: CancellationException) {
                throw e
            } catch (e: AppError) {
                if (isFatal(e)) return fail(e, clock())
                warnings.getOrPut("inventory.vms") { ArrayList() }.add("${e.code.wire}: ${e.message}")
            }

            // 4. inventory.datastores
            try {
                val res = call("inventory.datastores", hostArgs(), 60)
                val dto = CoreEnvelope.json.decodeFromJsonElement(DatastoresResultDto.serializer(), res.data)
                repo.saveDatastores(hostId, dto.datastores, clock())
                dsSaved = dto.datastores.size
                methods["inventory.datastores"] = res.data
            } catch (e: CancellationException) {
                throw e
            } catch (e: AppError) {
                if (isFatal(e)) return fail(e, clock())
                warnings.getOrPut("inventory.datastores") { ArrayList() }.add("${e.code.wire}: ${e.message}")
            }

            // 5. inventory.network
            try {
                val res = call("inventory.network", hostArgs(), 60)
                val dto = CoreEnvelope.json.decodeFromJsonElement(NetworkResultDto.serializer(), res.data)
                repo.saveNetwork(hostId, dto, clock())
                methods["inventory.network"] = res.data
            } catch (e: CancellationException) {
                throw e
            } catch (e: AppError) {
                if (isFatal(e)) return fail(e, clock())
                warnings.getOrPut("inventory.network") { ArrayList() }.add("${e.code.wire}: ${e.message}")
            }

            // 6. sensors.list (пустой список — норма для хостов без IPMI).
            try {
                val res = call("sensors.list", hostArgs(), 60)
                val dto = CoreEnvelope.json.decodeFromJsonElement(SensorsResultDto.serializer(), res.data)
                repo.saveSensors(hostId, dto.sensors, clock())
                sensorsSaved = dto.sensors.size
                methods["sensors.list"] = res.data
            } catch (e: CancellationException) {
                throw e
            } catch (e: AppError) {
                if (isFatal(e)) return fail(e, clock())
                warnings.getOrPut("sensors.list") { ArrayList() }.add("${e.code.wire}: ${e.message}")
            }
        }

        // 7. events.query: инкрементально от последнего события (Е.4) или окно 24 ч.
        try {
            val now = clock()
            val sinceMs = if (incremental) {
                MonitorPolicy.eventsSinceMs(now, runCatching { repo.lastEventTs(hostId) }.getOrNull())
            } else {
                now - EVENTS_WINDOW_MS
            }
            val args = buildJsonObject {
                put("hostId", hostId)
                put("sinceMs", sinceMs)
                put("limit", EVENTS_LIMIT)
                put("minSeverity", "")
            }
            val res = call("events.query", args, 60)
            val dto = CoreEnvelope.json.decodeFromJsonElement(EventsResultDto.serializer(), res.data)
            repo.saveEvents(hostId, dto.events, now)
            eventsSaved = dto.events.size
            methods["events.query"] = res.data
        } catch (e: CancellationException) {
            throw e
        } catch (e: AppError) {
            if (isFatal(e)) return fail(e, clock())
            warnings.getOrPut("events.query") { ArrayList() }.add("${e.code.wire}: ${e.message}")
        }

        // 7b. tasks.recent: лента последних задач (этап 7; повторный вызов
        // обновляет state/progress существующих задач через REPLACE).
        try {
            val args = buildJsonObject {
                put("hostId", hostId)
                put("limit", TASKS_LIMIT)
            }
            val res = call("tasks.recent", args, 60)
            val dto = CoreEnvelope.json.decodeFromJsonElement(TasksResultDto.serializer(), res.data)
            repo.saveTasks(hostId, dto.tasks, clock())
            tasksSaved = dto.tasks.size
            methods["tasks.recent"] = res.data
        } catch (e: CancellationException) {
            throw e
        } catch (e: AppError) {
            if (isFatal(e)) return fail(e, clock())
            warnings.getOrPut("tasks.recent") { ArrayList() }.add("${e.code.wire}: ${e.message}")
        }

        // 8. perf.query: HostSystem, ключевые счётчики.
        try {
            val now = clock()
            val poll = repo.getPollState(hostId)
            val lastPerf = poll?.lastPerfTs?.takeIf { it > 0 }
            val primary = !incremental || lastPerf == null
            var startMs: Long
            var intervalSec = PERF_INTERVAL_SEC
            if (primary) {
                startMs = now - PERF_PRIMARY_WINDOW_MS
            } else {
                val lp = lastPerf
                startMs = lp - PERF_OVERLAP_MS
                if (now - lp > PERF_GAP_MS) {
                    // Приложение не работало > 30 мин — 5-минутный интервал.
                    intervalSec = PERF_INTERVAL_FALLBACK_SEC
                }
            }
            val perf = queryPerf(hostId, hostMor, startMs, now, intervalSec, ::call)
            val saved = repo.savePerf(hostId, EntityTypes.HOST_SYSTEM, hostMor, hostName.ifEmpty { hostMor }, perf, clock())
            if (saved > lastPerfTs) lastPerfTs = saved
            perfSeries += perf.series.size
            perfSamples += perf.series.sumOf { s ->
                s.points.count { pt -> pt.size >= 2 && pt[1] != null && pt[1] != JsonNull }
            }
            perfMissing = perf.missing.map { it.counter }
            methods["perf.query"] = CoreEnvelope.json.encodeToJsonElement(PerfQueryResultDto.serializer(), perf)

            // Первичный сбор: дополнительно interval 300 (на 6.7 не поддерживается — warning).
            if (primary) {
                try {
                    val perf300 = queryPerf(hostId, hostMor, startMs, now, PERF_INTERVAL_FALLBACK_SEC, ::call)
                    val saved300 = repo.savePerf(hostId, EntityTypes.HOST_SYSTEM, hostMor, hostName.ifEmpty { hostMor }, perf300, clock())
                    if (saved300 > lastPerfTs) lastPerfTs = saved300
                    perfSeries += perf300.series.size
                } catch (e: CancellationException) {
                    throw e
                } catch (e: AppError) {
                    if (isFatal(e)) throw e
                    warnings.getOrPut("perf.query[300]") { ArrayList() }
                        .add("${e.code.wire}: ${e.message}")
                }
            }
            if (lastPerfTs > 0) repo.setLastPerfTs(hostId, lastPerfTs)

            // 8b. perf.query для ВМ (этап 7): включённые ВМ, тот же интервал и окно.
            val vmTargets = runCatching { repo.vmPerfTargets(hostId) }.getOrDefault(emptyList())
                .filter { it.powerState.equals("poweredOn", ignoreCase = true) && it.morId.isNotBlank() }
            for (vm in vmTargets) {
                try {
                    val vmPerf = queryPerf(
                        hostId = hostId,
                        entityMorId = vm.morId,
                        startMs = startMs,
                        endMs = now,
                        intervalSec = intervalSec,
                        call = ::call,
                        counters = VM_COUNTERS,
                        entityType = EntityTypes.VIRTUAL_MACHINE,
                    )
                    repo.savePerf(
                        hostId,
                        EntityTypes.VIRTUAL_MACHINE,
                        vm.morId,
                        vm.name.ifEmpty { vm.morId },
                        vmPerf,
                        clock(),
                    )
                    perfSeries += vmPerf.series.size
                    perfSamples += vmPerf.series.sumOf { s ->
                        s.points.count { pt -> pt.size >= 2 && pt[1] != null && pt[1] != JsonNull }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: AppError) {
                    if (isFatal(e)) throw e
                    warnings.getOrPut("perf.query[${vm.morId}]") { ArrayList() }
                        .add("${e.code.wire}: ${e.message}")
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: AppError) {
            if (isFatal(e)) return fail(e, clock())
            warnings.getOrPut("perf.query") { ArrayList() }.add("${e.code.wire}: ${e.message}")
        }

        // 9. caps.detect + license.info (вместе с инвентарём, раз в 5 минут).
        if (doInventory) {
            try {
                val res = call("caps.detect", hostArgs(), 60)
                val caps = CoreEnvelope.json.decodeFromJsonElement(CapsDto.serializer(), res.data)
                methods["caps.detect"] = res.data
                var license: LicenseInfoDto? = null
                try {
                    val licRes = call("license.info", hostArgs(), 60)
                    license = runCatching {
                        CoreEnvelope.json.decodeFromJsonElement(LicenseInfoDto.serializer(), licRes.data)
                    }.getOrNull()
                    methods["license.info"] = licRes.data
                } catch (e: CancellationException) {
                    throw e
                } catch (e: AppError) {
                    if (isFatal(e)) throw e
                    warnings.getOrPut("license.info") { ArrayList() }.add("${e.code.wire}: ${e.message}")
                }
                repo.saveCaps(hostId, caps, license, clock())
            } catch (e: CancellationException) {
                throw e
            } catch (e: AppError) {
                if (isFatal(e)) return fail(e, clock())
                warnings.getOrPut("caps.detect") { ArrayList() }.add("${e.code.wire}: ${e.message}")
            }
        }

        // 10. Успешный опрос: lastSuccessAt/lastPollAt, сброс backoff;
        // lastInventoryAt — только если инвентарь действительно выполнялся.
        val finished = clock()
        repo.markPollSuccess(hostId, finished)
        if (doInventory) repo.markInventoryDone(hostId, finished)

        // 11. Горячий даунсэмплинг после опроса (ошибка не валит сбор).
        runCatching { repo.downsample(finished) }

        return Outcome(
            ok = true,
            hostId = hostId,
            collectedAtMs = finished,
            warnings = warnings.mapValues { it.value.toList() },
            hostMorId = hostMor,
            vms = vmsSaved,
            datastores = dsSaved,
            events = eventsSaved,
            tasks = tasksSaved,
            sensors = sensorsSaved,
            perfSeries = perfSeries,
            perfSamples = perfSamples,
            perfMissing = perfMissing,
            raw = buildRaw(finished, hostId, methods, warnings),
        )
    }

    /**
     * Быстрый опрос (Е.4): 20 с, только ключевые серии (cpu/mem/net.usage.average)
     * и только при открытом экране хоста (foreground service).
     *
     * Окно — последние 60 с с interval 20 (перекрытие закрывает пропуски);
     * lastPerfTs НЕ сдвигается — полный базовый опрос продолжает курсор всех
     * KEY_COUNTERS, а сэмплы ключевых серий перезаписываются по PK.
     */
    suspend fun collectFast(hostId: String): Outcome {
        val started = clock()
        val warnings = LinkedHashMap<String, MutableList<String>>()
        val methods = LinkedHashMap<String, JsonElement>()
        var perfSeries = 0
        var perfSamples = 0
        var perfMissing: List<String> = emptyList()

        fun addWarnings(method: String, list: List<String>) {
            if (list.isNotEmpty()) warnings.getOrPut(method) { ArrayList() }.addAll(list)
        }

        suspend fun call(method: String, args: JsonObject, timeoutSec: Int? = null): CoreCallResult {
            val t0 = System.nanoTime()
            try {
                val res = core.call(method, args, hostId, timeoutSec)
                val dur = (System.nanoTime() - t0) / 1_000_000
                repo.appendAudit(hostId, "wsapi", method, redactArgs(args).toString(), "OK", dur)
                addWarnings(method, res.warnings)
                return res
            } catch (e: CancellationException) {
                throw e
            } catch (e: AppError) {
                val dur = (System.nanoTime() - t0) / 1_000_000
                repo.appendAudit(hostId, "wsapi", method, redactArgs(args).toString(), e.code.wire, dur)
                throw e
            }
        }

        suspend fun fail(e: AppError, now: Long): Outcome {
            repo.markPollFailure(hostId, e.code.wire, now)
            return Outcome(
                ok = false,
                hostId = hostId,
                collectedAtMs = now,
                warnings = warnings.mapValues { it.value.toList() },
                errorCode = e.code.wire,
                errorMessage = e.message,
                raw = buildRaw(now, hostId, methods, warnings),
            )
        }

        val mor = runCatching { repo.hostSystemMor(hostId) }.getOrNull()
        if (mor.isNullOrBlank()) {
            // Инвентаря ещё не было — выполняем обычный базовый опрос.
            return collect(hostId, incremental = true)
        }

        try {
            val now = clock()
            val perf = queryPerf(
                hostId = hostId,
                entityMorId = mor,
                startMs = MonitorPolicy.fastPerfStartMs(now),
                endMs = now,
                intervalSec = PERF_INTERVAL_SEC,
                call = ::call,
                counters = FAST_COUNTERS,
            )
            val saved = repo.savePerf(hostId, EntityTypes.HOST_SYSTEM, mor, mor, perf, clock())
            perfSeries = perf.series.size
            perfSamples = perf.series.sumOf { s ->
                s.points.count { pt -> pt.size >= 2 && pt[1] != null && pt[1] != JsonNull }
            }
            perfMissing = perf.missing.map { it.counter }
            methods["perf.query"] = CoreEnvelope.json.encodeToJsonElement(PerfQueryResultDto.serializer(), perf)
            if (saved <= 0) {
                // Сэмплы могли не сохраниться — это не ошибка сети, но и не успех опроса.
                warnings.getOrPut("perf.query") { ArrayList() }.add("no points in the fast poll window")
            }

            // Ключевые серии включённых ВМ (этап 7): cpu/mem/net за последние 60 с.
            val vmTargets = runCatching { repo.vmPerfTargets(hostId) }.getOrDefault(emptyList())
                .filter { it.powerState.equals("poweredOn", ignoreCase = true) && it.morId.isNotBlank() }
            for (vm in vmTargets) {
                try {
                    val vmPerf = queryPerf(
                        hostId = hostId,
                        entityMorId = vm.morId,
                        startMs = MonitorPolicy.fastPerfStartMs(now),
                        endMs = now,
                        intervalSec = PERF_INTERVAL_SEC,
                        call = ::call,
                        counters = FAST_COUNTERS,
                        entityType = EntityTypes.VIRTUAL_MACHINE,
                    )
                    repo.savePerf(
                        hostId,
                        EntityTypes.VIRTUAL_MACHINE,
                        vm.morId,
                        vm.name.ifEmpty { vm.morId },
                        vmPerf,
                        clock(),
                    )
                    perfSeries += vmPerf.series.size
                    perfSamples += vmPerf.series.sumOf { s ->
                        s.points.count { pt -> pt.size >= 2 && pt[1] != null && pt[1] != JsonNull }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: AppError) {
                    if (isFatal(e)) throw e
                    warnings.getOrPut("perf.query[${vm.morId}]") { ArrayList() }
                        .add("${e.code.wire}: ${e.message}")
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: AppError) {
            return fail(e, clock())
        } catch (e: Exception) {
            repo.markPollFailure(hostId, ErrorCode.INTERNAL.wire, clock())
            return Outcome(
                ok = false,
                hostId = hostId,
                collectedAtMs = clock(),
                warnings = warnings.mapValues { it.value.toList() },
                errorCode = ErrorCode.INTERNAL.wire,
                errorMessage = e.message ?: "internal error",
                raw = buildRaw(clock(), hostId, methods, warnings),
            )
        }

        val finished = clock()
        repo.markPollSuccess(hostId, finished)
        return Outcome(
            ok = true,
            hostId = hostId,
            collectedAtMs = finished,
            warnings = warnings.mapValues { it.value.toList() },
            hostMorId = mor,
            perfSeries = perfSeries,
            perfSamples = perfSamples,
            perfMissing = perfMissing,
            raw = buildRaw(finished, hostId, methods, warnings),
        )
    }

    /** Регистрация успешного подключения в БД (вызывается UI/движком после session.connect). */
    suspend fun onConnected(
        hostId: String,
        url: String,
        tlsMode: String,
        pinSha256: String?,
        result: ConnectResultDto?,
        user: String = "",
    ) {
        repo.ensureHost(hostId, url, tlsMode = tlsMode, pinSha256 = pinSha256, user = user)
        repo.markConnected(hostId, result)
    }

    private suspend fun queryPerf(
        hostId: String,
        entityMorId: String,
        startMs: Long,
        endMs: Long,
        intervalSec: Int,
        call: suspend (String, JsonObject, Int?) -> CoreCallResult,
        counters: List<String> = KEY_COUNTERS,
        entityType: String = EntityTypes.HOST_SYSTEM,
    ): PerfQueryResultDto {
        val args = buildJsonObject {
            put("hostId", hostId)
            put("entityType", entityType)
            put("entityId", entityMorId)
            put("counters", JsonArray(counters.map { JsonPrimitive(it) }))
            put("startMs", startMs)
            put("endMs", endMs)
            put("intervalSec", intervalSec)
        }
        return try {
            val res = call("perf.query", args, 60)
            CoreEnvelope.json.decodeFromJsonElement(PerfQueryResultDto.serializer(), res.data)
        } catch (e: AppError) {
            if (e.code == ErrorCode.UNSUPPORTED_VERSION && intervalSec == PERF_INTERVAL_FALLBACK_SEC) {
                // ESXi 6.7 не поддерживает 300 с — берём 20 с за последний час.
                val fallbackStart = maxOf(startMs, endMs - PERF_PRIMARY_WINDOW_MS)
                val retryArgs = buildJsonObject {
                    put("hostId", hostId)
                    put("entityType", entityType)
                    put("entityId", entityMorId)
                    put("counters", JsonArray(counters.map { JsonPrimitive(it) }))
                    put("startMs", fallbackStart)
                    put("endMs", endMs)
                    put("intervalSec", PERF_INTERVAL_SEC)
                }
                val res = call("perf.query", retryArgs, 60)
                CoreEnvelope.json.decodeFromJsonElement(PerfQueryResultDto.serializer(), res.data)
            } else {
                throw e
            }
        }
    }

    private fun buildRaw(
        ts: Long,
        hostId: String,
        methods: Map<String, JsonElement>,
        warnings: Map<String, List<String>>,
    ): JsonObject = buildJsonObject {
        put("collectedAtMs", ts)
        put("hostId", hostId)
        put("methods", JsonObject(methods))
        put(
            "warnings",
            JsonObject(warnings.mapValues { (_, v) -> JsonArray(v.map { JsonPrimitive(it) }) }),
        )
    }
}
