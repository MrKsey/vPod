package app.vpod.console.data

import android.content.Context
import androidx.room.withTransaction
import app.vpod.console.core.CapsDto
import app.vpod.console.core.CoreEnvelope
import app.vpod.console.core.DatastoreDto
import app.vpod.console.core.EventDto
import app.vpod.console.core.HostAboutDto
import app.vpod.console.core.HostSummaryDto
import app.vpod.console.core.LicenseInfoDto
import app.vpod.console.core.NetworkResultDto
import app.vpod.console.core.PnicDto
import app.vpod.console.core.VnicDto
import app.vpod.console.core.VswitchDto
import app.vpod.console.core.PerfQueryResultDto
import app.vpod.console.core.SensorDto
import app.vpod.console.core.SeriesDto
import app.vpod.console.core.TaskDto
import app.vpod.console.core.VmDto
import app.vpod.console.data.db.AppDatabase
import app.vpod.console.data.db.AuditLogEntity
import app.vpod.console.data.db.DatastoreSnapshotEntity
import app.vpod.console.data.db.EntityEntity
import app.vpod.console.data.db.EventEntity
import app.vpod.console.data.db.HostCapabilityEntity
import app.vpod.console.data.db.HostEntity
import app.vpod.console.data.db.MaintenanceStateEntity
import app.vpod.console.data.db.MetricDefEntity
import app.vpod.console.data.db.MetricSampleEntity
import app.vpod.console.data.db.NetworkSnapshotEntity
import app.vpod.console.data.db.PollStateEntity
import app.vpod.console.data.db.RawPayloadEntity
import app.vpod.console.data.db.SamplePoint
import app.vpod.console.data.db.SensorSnapshotEntity
import app.vpod.console.data.db.TaskEntity
import app.vpod.console.data.db.VmSnapshotEntity
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.io.File

/** Типы сущностей entity.entityType. */
object EntityTypes {
    const val HOST_SYSTEM = "HostSystem"
    const val VIRTUAL_MACHINE = "VirtualMachine"
    const val DATASTORE = "Datastore"
    const val NETWORK = "Network"
    const val SENSOR = "Sensor"
}

/** Результат прореживания и выборки графика (Е.6). */
data class SeriesQueryResult(
    val resolution: String,
    val points: List<SamplePoint>,
    val hasGaps: Boolean,
    val rawPoints: Int,
)

data class DownsampleResult(
    val rolledUpAt: Long,
    val rawRowsBefore: Long,
    val rollup5mRows: Long,
    val rollup1hRows: Long,
)

data class RetentionResult(
    val deletedRows: Int,
    val appliedAt: Long,
)

data class SizeCheckResult(
    val sizeBytes: Long,
    val trimmedRows: Int,
    val trimmedBySizeLimit: Boolean,
)

data class ExportResult(
    val file: File,
    val format: String,
    val rows: Int,
    val bytes: Long,
)

/** Последние значения ключевых метрик хоста из Room (карточки и плитки, этап 5). */
data class HostMetrics(
    val cpuPct: Double?,
    val memPct: Double?,
    val uptimeSec: Double?,
    val diskPct: Double?,
    val datastoreTotalBytes: Long,
    val datastoreFreeBytes: Long,
    val vmsTotal: Int,
    val vmsRunning: Int,
)

/** Строка списка ВМ дашборда (entity + vm_snapshot). */
data class VmRowData(
    val entityId: Long,
    val morId: String,
    val name: String,
    val powerState: String,
    val numCpu: Int?,
    val memoryMB: Long?,
    val guestFullName: String,
    val toolsStatus: String,
    val guestIp: String?,
    val snapshotCount: Int?,
)

/** Строка списка хранилищ дашборда (entity + datastore_snapshot). */
data class DatastoreRowData(
    val entityId: Long,
    val name: String,
    val type: String,
    val capacityBytes: Long,
    val freeBytes: Long,
    val accessible: Boolean,
)

/** Цель сбора метрик ВМ (entity + vm_snapshot, этап 7). */
data class VmPerfTarget(
    val morId: String,
    val name: String,
    val powerState: String,
)

/** Данные карточки ВМ (всё из Room, этап 7). */
data class VmDetailData(
    val entityId: Long,
    val morId: String,
    val name: String,
    val powerState: String,
    val connectionState: String,
    val numCpu: Int?,
    val memoryMB: Long?,
    val guestFullName: String,
    val toolsStatus: String,
    val guestIp: String?,
    val hostMor: String?,
    val snapshotCount: Int?,
    val cpuMhz: Double?,
    val memUsageMb: Double?,
    val cpuPct: Double?,
    val memPct: Double?,
    val diskPct: Double?,
    val netKbps: Double?,
    val cpuSeries: List<SamplePoint>,
    val memSeries: List<SamplePoint>,
    val netSeries: List<SamplePoint>,
    val diskSeries: List<SamplePoint>,
    val hostAlias: String,
    val hostUrl: String,
    val stale: Boolean,
    val lastSuccessAt: Long?,
)

/** Событие хоста для ленты (event + имя ВМ из entity, этап 7). */
data class EventRowData(
    val eventKey: String,
    val ts: Long,
    val type: String,
    val severity: String,
    val message: String,
    val vmMor: String?,
    val vmName: String?,
    val userName: String,
)

/** Задача хоста для ленты (task, этап 7). */
data class TaskRowData(
    val taskKey: String,
    val ts: Long,
    val description: String,
    val state: String,
    val progress: Int?,
    val errorMsg: String?,
)

/** Датчик оборудования (sensor_snapshot, этап 7). */
data class SensorRowData(
    val sensorId: String,
    val name: String,
    val sensorType: String,
    val value: Double?,
    val unit: String,
    val status: String,
)

/** Обзор хоста для карточки списка «Хосты» (всё из Room). */
data class HostOverview(
    val host: HostEntity,
    val poll: PollStateEntity?,
    val stale: Boolean,
    val metrics: HostMetrics,
)

/** Сеть хоста из network_snapshot (этап 15: секция Network на дашборде). */
data class NetworkData(
    val pnics: List<PnicDto> = emptyList(),
    val vnics: List<VnicDto> = emptyList(),
    val vswitches: List<VswitchDto> = emptyList(),
)

/** Данные дашборда хоста (всё из Room, этап 5). */
data class HostDashboardData(
    val host: HostEntity?,
    val poll: PollStateEntity?,
    val stale: Boolean,
    val metrics: HostMetrics,
    val vms: List<VmRowData>,
    val datastores: List<DatastoreRowData>,
    val cpuSeries: List<SamplePoint>,
    val memSeries: List<SamplePoint>,
    val netSeries: List<SamplePoint>,
    val diskSeries: List<SamplePoint>,
    // Этап 15: лицензия, сеть, раздельные серии сети (received/transmitted).
    val license: LicenseInfoDto? = null,
    val networks: NetworkData = NetworkData(),
    val netRxSeries: List<SamplePoint> = emptyList(),
    val netTxSeries: List<SamplePoint> = emptyList(),
)

/** Сводка по хосту для главного экрана: всё из Room (экран не ходит в сеть). */
data class DbSummary(
    val hostId: String,
    val hostUrl: String?,
    val productVersion: String?,
    val build: String?,
    val apiVersion: String?,
    val vms: Int,
    val datastores: Int,
    val events: Int,
    val sensors: Int,
    val samples: Long,
    val rollup5m: Long,
    val rollup1h: Long,
    val series: Long,
    val lastSuccessAt: Long?,
    val lastPollAt: Long?,
    val lastErrorCode: String?,
    val stale: Boolean,
    val failCount: Int,
    val backoffUntil: Long?,
    val dbSizeBytes: Long,
    val lastDownsampleAt: Long?,
)

data class DebugTableStat(val table: String, val rows: Long)

data class DebugStats(
    val dbSizeBytes: Long,
    val dbLogicalBytes: Long,
    val tables: List<DebugTableStat>,
    val oldestTs: Long?,
    val newestTs: Long?,
    val lastPollAt: Long?,
    val lastDownsampleAt: Long?,
    val lastRetentionAt: Long?,
    val lastSizeCheckAt: Long?,
    val trimmedBySizeLimit: Boolean,
    val seriesCount: Long,
    val seriesCountForHost: Long?,
    val pollStates: List<PollStateEntity>,
)

/**
 * Репозиторий хранилища (этап 3, Приложение Е): все записи опроса — одной
 * транзакцией, справочники metric_def/entity без дублей, poll_state с backoff,
 * даунсэмплинг 5m/1h, ретеншен батчами по 5000, предохранитель 300 МБ,
 * выборка графиков и экспорт CSV/JSON из Room.
 */
class MonitorRepository(
    private val db: AppDatabase,
    private val clock: () -> Long = System::currentTimeMillis,
    private val fileSizeProvider: (() -> Long)? = null,
) {
    private val json: Json = CoreEnvelope.json

    companion object {
        const val INSERT_CHUNK = 500
        const val EXPORT_FORMAT_VERSION = 1
        private const val MAX_BATCH_ITERATIONS = 20_000
        private const val MAX_TRIM_ITERATIONS = 2_000

        fun create(context: Context, clock: () -> Long = System::currentTimeMillis): MonitorRepository {
            val app = context.applicationContext
            val db = AppDatabase.get(app)
            return MonitorRepository(db, clock) {
                val base = app.getDatabasePath(AppDatabase.NAME)
                listOf(base, File(base.path + "-wal"), File(base.path + "-shm"))
                    .filter { it.exists() }
                    .sumOf { it.length() }
            }
        }
    }

    // ------------------------------------------------------------------ hosts

    /** Заводит хост в БД (идемпотентно), создаёт poll_state. */
    suspend fun ensureHost(
        hostId: String,
        url: String,
        tlsMode: String? = null,
        pinSha256: String? = null,
        pollIntervalSec: Int = MonitorPolicy.DEFAULT_POLL_INTERVAL_SEC,
        alias: String = "",
        user: String = "",
    ): HostEntity {
        val existing = db.hostDao().get(hostId)
        if (existing != null) {
            val sameUrl = existing.url == url
            val sameTls = existing.tlsMode == tlsMode
            val samePin = existing.pinSha256 == pinSha256
            val sameUser = user.isEmpty() || existing.user == user
            if (!sameUrl || !sameTls || !samePin || !sameUser) {
                db.hostDao().save(
                    existing.copy(
                        url = url,
                        tlsMode = tlsMode,
                        pinSha256 = pinSha256,
                        user = if (user.isEmpty()) existing.user else user,
                    ),
                )
            }
            ensurePollState(hostId)
            return db.hostDao().get(hostId) ?: existing
        }
        val now = clock()
        val host = HostEntity(
            id = hostId,
            alias = alias,
            url = url,
            user = user,
            tlsMode = tlsMode,
            pinSha256 = pinSha256,
            pollIntervalSec = pollIntervalSec,
            createdAt = now,
        )
        db.withTransaction {
            db.hostDao().save(host)
            db.pollStateDao().upsert(emptyPollState(hostId))
        }
        return host
    }

    private suspend fun ensurePollState(hostId: String) {
        if (db.pollStateDao().get(hostId) == null) {
            db.pollStateDao().upsert(emptyPollState(hostId))
        }
    }

    private fun emptyPollState(hostId: String) = PollStateEntity(
        hostId = hostId,
        lastPollAt = null,
        lastEventKey = null,
        lastPerfTs = null,
        lastInventoryAt = null,
        failCount = 0,
        backoffUntil = null,
    )

    /**
     * Е.8: при смене отпечатка сертификата — новый hostId (hostKey#pin8),
     * старый хост помечается (enabled=0, TLS_PIN_MISMATCH), данные старого
     * хоста остаются до явного удаления.
     */
    suspend fun resolveHostId(hostKey: String, pinSha256: String?): String {
        val existing = db.hostDao().get(hostKey) ?: return hostKey
        val oldPin = existing.pinSha256
        if (pinSha256.isNullOrBlank() || oldPin.isNullOrBlank() || oldPin.equals(pinSha256, ignoreCase = true)) {
            return hostKey
        }
        val newPin = pinSha256.lowercase()
        val newId = "$hostKey#${newPin.take(8)}"
        if (db.hostDao().get(newId) != null) return newId
        val now = clock()
        db.withTransaction {
            db.hostDao().markError(hostKey, "TLS_PIN_MISMATCH")
            db.hostDao().setEnabled(hostKey, 0)
            db.hostDao().save(
                HostEntity(
                    id = newId,
                    alias = existing.alias,
                    url = existing.url,
                    user = existing.user,
                    tlsMode = existing.tlsMode,
                    pinSha256 = newPin,
                    pollIntervalSec = existing.pollIntervalSec,
                    createdAt = now,
                    enabled = 1,
                ),
            )
            db.pollStateDao().upsert(emptyPollState(newId))
        }
        return newId
    }

    suspend fun markConnected(hostId: String, result: app.vpod.console.core.ConnectResultDto?) {
        val now = clock()
        db.withTransaction {
            ensurePollState(hostId)
            db.hostDao().markConnected(hostId, now)
            if (result != null) {
                db.hostDao().updateVersions(
                    hostId,
                    result.hostApiVersion.ifEmpty { null },
                    result.productVersion.ifEmpty { null },
                    result.build.ifEmpty { null },
                )
            }
            db.hostDao().markError(hostId, null)
        }
    }

    suspend fun markPollSuccess(hostId: String, now: Long = clock()) {
        db.withTransaction {
            ensurePollState(hostId)
            db.hostDao().markSuccess(hostId, now)
            db.pollStateDao().markPollSuccess(hostId, now)
        }
    }

    /** Отметка выполненного инвентаря (Е.4: инвентарь раз в 5 минут). */
    suspend fun markInventoryDone(hostId: String, now: Long = clock()) {
        ensurePollState(hostId)
        db.pollStateDao().markInventoryDone(hostId, now)
    }

    /** Сброс backoff (например, после восстановления сети) — следующий опрос сразу. */
    suspend fun clearBackoff(hostId: String) {
        runCatching { db.pollStateDao().clearBackoff(hostId) }
    }

    /** ts последнего события хоста — курсор инкрементального events.query (Е.4). */
    suspend fun lastEventTs(hostId: String): Long? = db.eventDao().maxTsForHost(hostId)

    /** Ошибка опроса: failCount++, backoffUntil = now + backoff(failCount); данные не стираются. */
    suspend fun markPollFailure(hostId: String, errorCode: String, now: Long = clock()): Long {
        var backoffUntil = now
        db.withTransaction {
            val st = db.pollStateDao().get(hostId) ?: emptyPollState(hostId)
            val fails = st.failCount + 1
            backoffUntil = now + MonitorPolicy.backoffMs(fails)
            db.pollStateDao().upsert(st.copy(lastPollAt = now, failCount = fails, backoffUntil = backoffUntil))
            db.hostDao().markError(hostId, errorCode)
        }
        return backoffUntil
    }

    suspend fun markError(hostId: String, errorCode: String?) {
        db.hostDao().markError(hostId, errorCode)
    }

    suspend fun getHost(hostId: String): HostEntity? = db.hostDao().get(hostId)

    suspend fun listHosts(): List<HostEntity> = db.hostDao().getAll()

    suspend fun setHostEnabled(hostId: String, enabled: Boolean) = db.hostDao().setEnabled(hostId, if (enabled) 1 else 0)

    suspend fun setPollInterval(hostId: String, intervalSec: Int) =
        db.hostDao().setPollInterval(hostId, intervalSec.coerceAtLeast(10))

    /** Имя карточки хоста (alias; пустая строка — показывать адрес). */
    suspend fun setAlias(hostId: String, alias: String) = db.hostDao().setAlias(hostId, alias.trim())

    /** host.summary: hardware и runtime.inMaintenanceMode (этап 15, Overview). */
    suspend fun saveHostSummary(hostId: String, summary: HostSummaryDto, now: Long = clock()) {
        val hw = summary.hardware
        db.hostDao().updateSummary(
            hostId = hostId,
            vendor = hw.vendor.ifBlank { null },
            model = hw.model.ifBlank { null },
            cpuModel = hw.cpuModel.ifBlank { null },
            cpuMhz = hw.cpuMhz,
            cores = hw.numCpuCores.takeIf { it > 0 },
            threads = hw.numCpuThreads.takeIf { it > 0 },
            nics = hw.numNics.takeIf { it > 0 },
            inMaintenance = if (summary.runtime.inMaintenanceMode) 1 else 0,
            memoryBytes = hw.memorySizeBytes?.takeIf { it > 0 },
        )
    }

    /** Акцентный цвет карточки хоста (индекс палитры 0..15, -1 — по умолчанию). */
    suspend fun setAccentColor(hostId: String, color: Int) =
        db.hostDao().setAccentColor(hostId, color)

    /** Порядок карточек на главном экране (перетаскивание). */
    suspend fun saveHostOrder(hostIds: List<String>) {
        db.withTransaction {
            hostIds.forEachIndexed { index, id -> db.hostDao().setSortOrder(id, index) }
        }
    }

    /**
     * Редактирование подключения к хосту: адрес, логин, TLS-режим, пин,
     * имя и цвет карточки. Пароль хранится только в vpod_secure.
     */
    suspend fun updateHostConnection(
        hostId: String,
        url: String,
        user: String,
        tlsMode: String?,
        pinSha256: String?,
        alias: String,
        accentColor: Int,
    ) {
        db.hostDao().updateConnection(hostId, url.trim(), user.trim(), tlsMode, pinSha256, alias.trim(), accentColor)
    }

    /** Удаление хоста: каскадно удаляет все строки во всех таблицах (FK ON DELETE CASCADE). */
    suspend fun deleteHost(hostId: String) {
        db.hostDao().deleteById(hostId)
    }

    suspend fun getPollState(hostId: String): PollStateEntity? = db.pollStateDao().get(hostId)

    suspend fun listPollStates(): List<PollStateEntity> = db.pollStateDao().getAll()

    suspend fun setLastPerfTs(hostId: String, ts: Long) {
        db.withTransaction {
            ensurePollState(hostId)
            db.pollStateDao().setLastPerfTs(hostId, ts)
        }
    }

    // ------------------------------------------------------------- inventory

    /** host.about: версии хоста и entity HostSystem (MoRef из about.morId). */
    suspend fun saveHostAbout(hostId: String, about: HostAboutDto, now: Long = clock()): Long =
        db.withTransaction {
            ensurePollState(hostId)
            db.hostDao().updateVersions(
                hostId,
                about.apiVersion.ifEmpty { null },
                about.version.ifEmpty { null },
                about.build.ifEmpty { null },
            )
            val morId = about.morId.ifEmpty { "host" }
            val name = about.name.ifEmpty { morId }
            upsertEntity(hostId, EntityTypes.HOST_SYSTEM, morId, name, now)
        }

    suspend fun saveVms(hostId: String, vms: List<VmDto>, now: Long = clock()) {
        db.withTransaction {
            ensurePollState(hostId)
            val present = ArrayList<String>(vms.size)
            val snaps = ArrayList<VmSnapshotEntity>(vms.size)
            for (vm in vms) {
                if (vm.morId.isEmpty()) continue
                val entityId = upsertEntity(
                    hostId,
                    EntityTypes.VIRTUAL_MACHINE,
                    vm.morId,
                    vm.name.ifEmpty { vm.morId },
                    now,
                )
                present.add(vm.morId)
                snaps.add(
                    VmSnapshotEntity(
                        entityId = entityId,
                        powerState = vm.powerState,
                        numCpu = vm.numCpu,
                        memoryMB = vm.memoryMB,
                        guestFullName = vm.guestFullName,
                        toolsStatus = vm.toolsStatus,
                        guestIp = vm.guestIp,
                        hostMor = vm.hostMor,
                        connectionState = vm.connectionState,
                        snapshotCount = vm.snapshotCount,
                        rawJson = json.encodeToString(VmDto.serializer(), vm),
                    ),
                )
            }
            snaps.chunked(INSERT_CHUNK).forEach { db.snapshotDao().upsertVms(it) }
            markMissing(hostId, EntityTypes.VIRTUAL_MACHINE, present, now)
        }
    }

    suspend fun saveDatastores(hostId: String, datastores: List<DatastoreDto>, now: Long = clock()) {
        db.withTransaction {
            ensurePollState(hostId)
            val present = ArrayList<String>(datastores.size)
            val snaps = ArrayList<DatastoreSnapshotEntity>(datastores.size)
            for (ds in datastores) {
                if (ds.morId.isEmpty()) continue
                val entityId = upsertEntity(
                    hostId,
                    EntityTypes.DATASTORE,
                    ds.morId,
                    ds.name.ifEmpty { ds.morId },
                    now,
                )
                present.add(ds.morId)
                snaps.add(
                    DatastoreSnapshotEntity(
                        entityId = entityId,
                        type = ds.type,
                        capacityBytes = ds.capacityBytes,
                        freeBytes = ds.freeBytes,
                        accessible = if (ds.accessible) 1 else 0,
                    ),
                )
            }
            snaps.chunked(INSERT_CHUNK).forEach { db.snapshotDao().upsertDatastores(it) }
            markMissing(hostId, EntityTypes.DATASTORE, present, now)
        }
    }

    suspend fun saveNetwork(hostId: String, network: NetworkResultDto, now: Long = clock()) {
        db.withTransaction {
            ensurePollState(hostId)
            val present = ArrayList<String>()
            val snaps = ArrayList<NetworkSnapshotEntity>()
            for (p in network.pnic) {
                val key = p.device.ifEmpty { "pnic" }
                val entityId = upsertEntity(hostId, EntityTypes.NETWORK, "pnic:$key", key, now)
                present.add("pnic:$key")
                snaps.add(NetworkSnapshotEntity(entityId, "pnic", json.encodeToString(app.vpod.console.core.PnicDto.serializer(), p)))
            }
            for (v in network.vnic) {
                val key = v.device.ifEmpty { "vnic" }
                val entityId = upsertEntity(hostId, EntityTypes.NETWORK, "vnic:$key", key, now)
                present.add("vnic:$key")
                snaps.add(NetworkSnapshotEntity(entityId, "vnic", json.encodeToString(app.vpod.console.core.VnicDto.serializer(), v)))
            }
            for (s in network.vswitch) {
                val key = s.name.ifEmpty { "vswitch" }
                val entityId = upsertEntity(hostId, EntityTypes.NETWORK, "vswitch:$key", key, now)
                present.add("vswitch:$key")
                snaps.add(NetworkSnapshotEntity(entityId, "vswitch", json.encodeToString(app.vpod.console.core.VswitchDto.serializer(), s)))
            }
            snaps.chunked(INSERT_CHUNK).forEach { db.snapshotDao().upsertNetworks(it) }
            markMissing(hostId, EntityTypes.NETWORK, present, now)
        }
    }

    suspend fun saveSensors(hostId: String, sensors: List<SensorDto>, now: Long = clock()) {
        db.withTransaction {
            ensurePollState(hostId)
            val present = ArrayList<String>(sensors.size)
            val snaps = ArrayList<SensorSnapshotEntity>(sensors.size)
            sensors.forEachIndexed { index, s ->
                val id = s.id.ifEmpty { "sensor-$index" }
                val entityId = upsertEntity(hostId, EntityTypes.SENSOR, id, s.name.ifEmpty { id }, now)
                present.add(id)
                snaps.add(
                    SensorSnapshotEntity(
                        entityId = entityId,
                        sensorId = id,
                        name = s.name,
                        sensorType = s.sensorType,
                        value = s.value,
                        unit = s.unit,
                        status = s.status,
                    ),
                )
            }
            snaps.chunked(INSERT_CHUNK).forEach { db.snapshotDao().upsertSensors(it) }
            markMissing(hostId, EntityTypes.SENSOR, present, now)
        }
    }

    private suspend fun markMissing(hostId: String, entityType: String, present: List<String>, now: Long) {
        if (present.isEmpty()) {
            db.entityDao().markAllMissing(hostId, entityType, now)
        } else {
            db.entityDao().markMissing(hostId, entityType, present, now)
        }
    }

    // ---------------------------------------------------------------- events

    /** События: вставка с IGNORE (PK hostId+eventKey), курсор lastEventKey — по max ts. */
    suspend fun saveEvents(hostId: String, events: List<EventDto>, now: Long = clock()): Int {
        val rows = events.filter { it.key != 0L }.map {
            EventEntity(
                hostId = hostId,
                eventKey = it.key.toString(),
                ts = it.tsMs,
                type = it.type,
                severity = it.severity,
                message = it.message,
                vmMor = it.vmMor,
                userName = it.userName,
            )
        }
        if (rows.isEmpty()) return 0
        db.withTransaction {
            ensurePollState(hostId)
            rows.chunked(INSERT_CHUNK).forEach { db.eventDao().insertAll(it) }
            val lastKey = rows.maxByOrNull { it.ts }?.eventKey
            if (lastKey != null) {
                val st = db.pollStateDao().get(hostId)
                if (st == null) {
                    db.pollStateDao().upsert(emptyPollState(hostId).copy(lastEventKey = lastKey, lastPollAt = now))
                } else {
                    db.pollStateDao().setLastEventKey(hostId, lastKey)
                }
            }
        }
        return rows.size
    }

    // ---------------------------------------------------------------- tasks

    /** Задачи: вставка с IGNORE (PK hostId+taskKey), лента recentTask (этап 7). */
    suspend fun saveTasks(hostId: String, tasks: List<TaskDto>, now: Long = clock()): Int {
        val rows = tasks.filter { it.key.isNotEmpty() }.map {
            TaskEntity(
                hostId = hostId,
                taskKey = it.key,
                ts = it.tsMs,
                description = it.description,
                state = it.state,
                progress = it.progress,
                errorMsg = it.errorMsg.ifEmpty { null },
            )
        }
        if (rows.isEmpty()) return 0
        db.withTransaction {
            ensurePollState(hostId)
            rows.chunked(INSERT_CHUNK).forEach { db.taskDao().insertAll(it) }
        }
        return rows.size
    }

    // ---------------------------------------------------------------- caps

    suspend fun saveCaps(hostId: String, caps: CapsDto, license: LicenseInfoDto?, now: Long = clock()) {
        val payload = buildJsonObject {
            put("caps", json.encodeToJsonElement(CapsDto.serializer(), caps))
            if (license != null) put("license", json.encodeToJsonElement(LicenseInfoDto.serializer(), license))
        }
        db.withTransaction {
            ensurePollState(hostId)
            db.capabilityDao().upsert(HostCapabilityEntity(hostId, payload.toString(), now))
            db.hostDao().updateCapabilities(
                hostId,
                caps.isFree?.let { if (it) 1 else 0 },
                caps.role.ifEmpty { null },
                if (caps.canWrite) 1 else 0,
                if (caps.ssh.enabled) 1 else 0,
            )
        }
    }

    // ----------------------------------------------------------------- perf

    /**
     * Сохранение результата perf.query: metric_def без дублей (UNIQUE hostId+entityType+metricKey),
     * metric_sample батчами по 500 в одной транзакции. null-значения (отрицательные
     * или отсутствующие) не пишутся — на графике это разрыв.
     * Возвращает максимальный ts сохранённых сэмплов (0, если точек нет).
     */
    suspend fun savePerf(
        hostId: String,
        entityType: String,
        entityMorId: String,
        entityName: String,
        result: PerfQueryResultDto,
        now: Long = clock(),
    ): Long = db.withTransaction {
        ensurePollState(hostId)
        val entityId = upsertEntity(hostId, entityType, entityMorId, entityName.ifEmpty { entityMorId }, now)
        var maxTs = 0L
        val samples = ArrayList<MetricSampleEntity>()
        for (series in result.series) {
            if (series.counter.isEmpty()) continue
            val metricId = upsertMetricDef(hostId, entityType, series.counter, series.unit, now, available = true)
            appendSamples(samples, metricId, entityId, series, maxTsHolder = null)?.let { if (it > maxTs) maxTs = it }
        }
        for (missing in result.missing) {
            if (missing.counter.isEmpty()) continue
            val metricId = upsertMetricDef(hostId, entityType, missing.counter, "", now, available = false)
            db.metricDefDao().markUnavailable(metricId, now)
        }
        samples.chunked(INSERT_CHUNK).forEach { db.metricSampleDao().insertAll(it) }
        maxTs
    }

    /** Разбирает series.points ([ts, value] или [ts, null]) в MetricSampleEntity. */
    private fun appendSamples(
        out: MutableList<MetricSampleEntity>,
        metricId: Long,
        entityId: Long,
        series: SeriesDto,
        maxTsHolder: Long?,
    ): Long? {
        var maxTs = maxTsHolder
        for (pt in series.points) {
            if (pt.size < 2) continue
            val ts = pt[0]?.jsonPrimitive?.longOrNull ?: continue
            val value = pt[1]?.jsonPrimitive?.doubleOrNull ?: continue
            out.add(MetricSampleEntity(metricId = metricId, entityId = entityId, ts = ts, value = value))
            if (maxTs == null || ts > maxTs) maxTs = ts
        }
        return maxTs
    }

    private suspend fun upsertEntity(
        hostId: String,
        entityType: String,
        morId: String,
        name: String,
        now: Long,
    ): Long {
        val dao = db.entityDao()
        val existing = dao.findId(hostId, entityType, morId)
        if (existing != null) {
            dao.touch(existing, name, now)
            return existing
        }
        val inserted = dao.insertIgnore(
            EntityEntity(
                hostId = hostId,
                entityType = entityType,
                morId = morId,
                name = name,
                lastSeenAt = now,
            ),
        )
        if (inserted > 0) return inserted
        return dao.findId(hostId, entityType, morId)
            ?: error("failed to create entity $hostId/$entityType/$morId")
    }

    private suspend fun upsertMetricDef(
        hostId: String,
        entityType: String,
        metricKey: String,
        unit: String,
        now: Long,
        available: Boolean,
    ): Long {
        val dao = db.metricDefDao()
        val flag = if (available) 1 else 0
        val existing = dao.findId(hostId, entityType, metricKey)
        if (existing != null) {
            dao.touch(existing, unit, now, flag)
            return existing
        }
        val inserted = dao.insertIgnore(
            MetricDefEntity(
                hostId = hostId,
                entityType = entityType,
                metricKey = metricKey,
                unit = unit,
                firstSeenAt = now,
                lastSeenAt = now,
                isAvailable = flag,
            ),
        )
        if (inserted > 0) return inserted
        val found = dao.findId(hostId, entityType, metricKey)
            ?: error("failed to create metric_def $hostId/$entityType/$metricKey")
        dao.touch(found, unit, now, flag)
        return found
    }

    /** Служебная запись в audit_log (без паролей: args уже отредактированы). */
    suspend fun appendAudit(
        hostId: String?,
        channel: String,
        method: String,
        paramsRedacted: String,
        resultCode: String,
        durationMs: Long,
        exitCode: Int? = null,
        outputTail: String? = null,
        ts: Long = clock(),
    ) {
        runCatching {
            db.auditLogDao().insert(
                AuditLogEntity(
                    hostId = hostId,
                    ts = ts,
                    channel = channel,
                    method = method,
                    paramsRedacted = paramsRedacted,
                    resultCode = resultCode,
                    durationMs = durationMs,
                    exitCode = exitCode,
                    outputTail = outputTail,
                ),
            )
        }
    }

    // ---------------------------------------------------------- обслуживание

    /**
     * Даунсэмплинг (Е.5): 5m из raw (AVG/MIN/MAX/COUNT по бакетам ts/300000),
     * затем 1h из 5m (взвешенное среднее). Только закрытые бакеты:
     * raw — старше 5 минут, 5m — старше 1 часа.
     */
    suspend fun downsample(now: Long = clock()): DownsampleResult {
        val rawBefore = db.metricSampleDao().countAll()
        val cutoff5m = now - MonitorPolicy.FIVE_MIN_MS
        val cutoff1h = now - MonitorPolicy.HOUR_MS
        db.rollupDao().build5m(cutoff5m, 0L)
        db.rollupDao().build1h(cutoff1h, 0L)
        db.withTransaction {
            val cur = db.maintenanceDao().get()
            if (cur == null) {
                db.maintenanceDao().upsert(MaintenanceStateEntity(id = 1, lastDownsampleAt = now))
            } else {
                db.maintenanceDao().setLastDownsampleAt(now)
            }
        }
        return DownsampleResult(
            rolledUpAt = now,
            rawRowsBefore = rawBefore,
            rollup5mRows = db.rollupDao().count5m(),
            rollup1hRows = db.rollupDao().count1h(),
        )
    }

    /** Ретеншен (Е.5): удаление батчами по 5000, затем PRAGMA incremental_vacuum. */
    suspend fun applyRetention(now: Long = clock(), config: RetentionConfig = RetentionConfig()): RetentionResult {
        val c = MonitorPolicy.retentionCutoffs(now, config)
        var total = 0
        total += deleteBatched { db.metricSampleDao().deleteBefore(c.rawBefore, MonitorPolicy.DELETE_BATCH) }
        total += deleteBatched { db.rollupDao().delete5mBefore(c.rollup5mBefore, MonitorPolicy.DELETE_BATCH) }
        total += deleteBatched { db.rollupDao().delete1hBefore(c.rollup1hBefore, MonitorPolicy.DELETE_BATCH) }
        total += deleteBatched { db.eventDao().deleteBefore(c.eventBefore, MonitorPolicy.DELETE_BATCH) }
        total += deleteBatched { db.taskDao().deleteBefore(c.taskBefore, MonitorPolicy.DELETE_BATCH) }
        total += deleteBatched { db.auditLogDao().deleteBefore(c.auditBefore, MonitorPolicy.DELETE_BATCH) }
        total += deleteBatched { db.rawPayloadDao().deleteBefore(c.rawPayloadBefore, MonitorPolicy.DELETE_BATCH) }
        vacuumIncremental()
        db.withTransaction {
            val cur = db.maintenanceDao().get()
            if (cur == null) {
                db.maintenanceDao().upsert(MaintenanceStateEntity(id = 1, lastRetentionAt = now))
            } else {
                db.maintenanceDao().setLastRetentionAt(now)
            }
        }
        return RetentionResult(total, now)
    }

    private suspend fun deleteBatched(delete: suspend () -> Int): Int {
        var total = 0
        var iterations = 0
        while (iterations < MAX_BATCH_ITERATIONS) {
            val n = delete()
            if (n <= 0) break
            total += n
            iterations++
        }
        return total
    }

    /**
     * Предохранитель размера БД (Е.5): при превышении лимита (300 МБ по умолчанию)
     * удаляются самые старые строки раньше срока — сначала сырые сэмплы, затем 5m, 1h,
     * события, raw_payload, audit_log; флаг trimmedBySizeLimit виден в настройках.
     */
    suspend fun enforceSizeLimit(
        now: Long = clock(),
        limitBytes: Long = MonitorPolicy.DB_SIZE_LIMIT_BYTES,
    ): SizeCheckResult {
        var size = databaseSizeBytes()
        var trimmed = 0
        var didTrim = false
        if (size > limitBytes) {
            val steps: List<suspend () -> Int> = listOf(
                { db.metricSampleDao().deleteOldest(MonitorPolicy.DELETE_BATCH) },
                { db.rollupDao().delete5mOldest(MonitorPolicy.DELETE_BATCH) },
                { db.rollupDao().delete1hOldest(MonitorPolicy.DELETE_BATCH) },
                { db.eventDao().deleteOldest(MonitorPolicy.DELETE_BATCH) },
                { db.rawPayloadDao().deleteOldest(MonitorPolicy.DELETE_BATCH) },
                { db.auditLogDao().deleteOldest(MonitorPolicy.DELETE_BATCH) },
            )
            var guard = 0
            loop@ while (size > limitBytes && guard < MAX_TRIM_ITERATIONS) {
                var deletedAny = false
                for (step in steps) {
                    val n = step()
                    guard++
                    if (n > 0) {
                        deletedAny = true
                        trimmed += n
                        didTrim = true
                    }
                    if (guard >= MAX_TRIM_ITERATIONS) break@loop
                }
                if (!deletedAny) break
                vacuumIncremental()
                size = databaseSizeBytes()
            }
            if (didTrim) vacuumIncremental()
            size = databaseSizeBytes()
        }
        db.withTransaction {
            val cur = db.maintenanceDao().get()
            if (cur == null) {
                db.maintenanceDao().upsert(
                    MaintenanceStateEntity(
                        id = 1,
                        lastSizeCheckAt = now,
                        dbSizeBytes = size,
                        trimmedBySizeLimit = if (didTrim) 1 else 0,
                        lastTrimAt = if (didTrim) now else null,
                    ),
                )
            } else {
                db.maintenanceDao().setSizeCheck(now, size, if (didTrim) 1 else 0, if (didTrim) now else null)
            }
        }
        return SizeCheckResult(sizeBytes = size, trimmedRows = trimmed, trimmedBySizeLimit = didTrim)
    }

    private fun vacuumIncremental() {
        runCatching { db.openHelper.writableDatabase.execSQL("PRAGMA incremental_vacuum") }
    }

    // ------------------------------------------------------------- графики

    /**
     * Выборка временного ряда для графика (Е.6): источник выбирается по
     * длине диапазона (raw ≤ 6 ч, 5m ≤ 14 дней, 1h — больше), прореживание
     * до ~maxPoints, флаг «есть пропуски». Выполняется вне UI-потока.
     */
    suspend fun querySeries(
        hostId: String,
        entityType: String,
        morId: String,
        metricKey: String,
        fromMs: Long,
        toMs: Long,
        maxPoints: Int = MonitorPolicy.MAX_CHART_POINTS,
    ): SeriesQueryResult {
        val empty = SeriesQueryResult("none", emptyList(), hasGaps = true, rawPoints = 0)
        val metricId = db.metricDefDao().findId(hostId, entityType, metricKey) ?: return empty
        val entityId = db.entityDao().findId(hostId, entityType, morId) ?: return empty
        val from = minOf(fromMs, toMs)
        val to = maxOf(fromMs, toMs)
        val resolution = MonitorPolicy.chooseResolution(to - from)
        val raw = when (resolution) {
            MonitorPolicy.Resolution.RAW ->
                db.metricSampleDao().rangeRaw(metricId, entityId, from, to)
            MonitorPolicy.Resolution.FIVE_MIN ->
                db.rollupDao().range5m(metricId, entityId, from, to)
            MonitorPolicy.Resolution.ONE_HOUR ->
                db.rollupDao().range1h(metricId, entityId, from, to)
        }
        val points = MonitorPolicy.aggregate(raw, from, to, maxPoints)
        return SeriesQueryResult(
            resolution = resolution.wire,
            points = points,
            hasGaps = MonitorPolicy.hasGaps(raw, resolution, from, to),
            rawPoints = raw.size,
        )
    }

    /** Список метрик хоста (для отладочного экрана и будущих графиков). */
    suspend fun listMetricDefs(hostId: String): List<MetricDefEntity> = db.metricDefDao().list(hostId)

    // -------------------------------------------------------------- экспорт

    /** Экспорт в JSON из Room: formatVersion=1, без секретов (паролей в БД нет). */
    suspend fun exportJson(hostId: String, fromMs: Long, toMs: Long, outDir: File): ExportResult {
        val now = clock()
        val host = db.hostDao().get(hostId) ?: throw IllegalArgumentException("host not found: $hostId")
        val caps = db.capabilityDao().get(hostId)
        val entities = db.entityDao().listAll(hostId)
        val defs = db.metricDefDao().list(hostId)
        val vmSnaps = db.snapshotDao().listVms(hostId)
        val dsSnaps = db.snapshotDao().listDatastores(hostId)
        val netSnaps = db.snapshotDao().listNetworks(hostId)
        val sensorSnaps = db.snapshotDao().listSensors(hostId)
        val poll = db.pollStateDao().get(hostId)
        val samples = db.exportDao().samples(hostId, fromMs, toMs)
        val r5 = db.exportDao().rollups5m(hostId, fromMs, toMs)
        val r1 = db.exportDao().rollups1h(hostId, fromMs, toMs)
        val events = db.exportDao().events(hostId, fromMs, toMs)
        val tasks = db.exportDao().tasks(hostId, fromMs, toMs)
        val raw = db.exportDao().rawPayloads(hostId, fromMs, toMs)

        val root = buildJsonObject {
            put("formatVersion", EXPORT_FORMAT_VERSION)
            put("exportedAtMs", now)
            put("hostId", hostId)
            put("fromMs", fromMs)
            put("toMs", toMs)
            put("host", json.encodeToJsonElement(HostEntity.serializer(), host))
            if (caps != null) {
                put(
                    "capabilities",
                    buildJsonObject {
                        put("json", caps.json)
                        put("detectedAt", caps.detectedAt)
                    },
                )
            }
            put("entities", json.encodeToJsonElement(kotlinx.serialization.builtins.ListSerializer(EntityEntity.serializer()), entities))
            put("metricDefs", json.encodeToJsonElement(kotlinx.serialization.builtins.ListSerializer(MetricDefEntity.serializer()), defs))
            put("vmSnapshots", json.encodeToJsonElement(kotlinx.serialization.builtins.ListSerializer(VmSnapshotEntity.serializer()), vmSnaps))
            put("datastoreSnapshots", json.encodeToJsonElement(kotlinx.serialization.builtins.ListSerializer(DatastoreSnapshotEntity.serializer()), dsSnaps))
            put("networkSnapshots", json.encodeToJsonElement(kotlinx.serialization.builtins.ListSerializer(NetworkSnapshotEntity.serializer()), netSnaps))
            put("sensorSnapshots", json.encodeToJsonElement(kotlinx.serialization.builtins.ListSerializer(SensorSnapshotEntity.serializer()), sensorSnaps))
            if (poll != null) put("pollState", json.encodeToJsonElement(PollStateEntity.serializer(), poll)) else put("pollState", JsonNull)
            put("events", json.encodeToJsonElement(kotlinx.serialization.builtins.ListSerializer(EventEntity.serializer()), events))
            put("tasks", json.encodeToJsonElement(kotlinx.serialization.builtins.ListSerializer(app.vpod.console.data.db.TaskEntity.serializer()), tasks))
            put("rawPayloads", json.encodeToJsonElement(kotlinx.serialization.builtins.ListSerializer(RawPayloadEntity.serializer()), raw))
            put("samples", exportArray(samples))
            put("rollup5m", exportArray(r5))
            put("rollup1h", exportArray(r1))
        }
        outDir.mkdirs()
        val file = File(outDir, "vpod-export-${sanitizeFileName(hostId)}-$now.json")
        file.writeText(json.encodeToString(JsonElement.serializer(), root), Charsets.UTF_8)
        val rows = entities.size + defs.size + vmSnaps.size + dsSnaps.size + netSnaps.size + sensorSnaps.size +
            events.size + tasks.size + raw.size + samples.size + r5.size + r1.size
        return ExportResult(file = file, format = "json", rows = rows, bytes = file.length())
    }

    private fun exportArray(rows: List<app.vpod.console.data.db.ExportSampleRow>): JsonArray =
        buildJsonArray {
            rows.forEach { add(json.encodeToJsonElement(app.vpod.console.data.db.ExportSampleRow.serializer(), it)) }
        }

    /** Экспорт в CSV: первая строка — formatVersion, затем заголовок и строки рядов. */
    suspend fun exportCsv(hostId: String, fromMs: Long, toMs: Long, outDir: File): ExportResult {
        val now = clock()
        val samples = db.exportDao().samples(hostId, fromMs, toMs)
        val r5 = db.exportDao().rollups5m(hostId, fromMs, toMs)
        val r1 = db.exportDao().rollups1h(hostId, fromMs, toMs)
        outDir.mkdirs()
        val file = File(outDir, "vpod-export-${sanitizeFileName(hostId)}-$now.csv")
        file.bufferedWriter(Charsets.UTF_8).use { w ->
            w.write("# formatVersion=$EXPORT_FORMAT_VERSION\n")
            w.write("# hostId=${csvEscape(hostId)} exportedAtMs=$now fromMs=$fromMs toMs=$toMs\n")
            w.write("source,metricKey,entityType,morId,entityName,unit,ts,value\n")
            writeCsvRows(w, "raw", samples)
            writeCsvRows(w, "5m", r5)
            writeCsvRows(w, "1h", r1)
        }
        return ExportResult(file = file, format = "csv", rows = samples.size + r5.size + r1.size, bytes = file.length())
    }

    private fun writeCsvRows(w: java.io.Writer, source: String, rows: List<app.vpod.console.data.db.ExportSampleRow>) {
        for (row in rows) {
            w.write(
                source + "," + csvEscape(row.metricKey) + "," + csvEscape(row.entityType) + "," +
                    csvEscape(row.morId) + "," + csvEscape(row.entityName) + "," + csvEscape(row.unit) + "," +
                    row.ts + "," + row.value + "\n",
            )
        }
    }

    private fun csvEscape(s: String): String =
        if (s.any { it == ',' || it == '"' || it == '\n' || it == '\r' }) {
            "\"" + s.replace("\"", "\"\"") + "\""
        } else {
            s
        }

    private fun sanitizeFileName(s: String): String = s.replace(Regex("[^A-Za-z0-9._-]"), "_")

    // ------------------------------------------------------------- отладка

    /** Логический размер БД: page_count × page_size. */
    fun logicalSizeBytes(): Long = runCatching {
        val sdb = db.openHelper.readableDatabase
        val pages = sdb.query("PRAGMA page_count").use { c -> if (c.moveToFirst()) c.getLong(0) else 0L }
        val pageSize = sdb.query("PRAGMA page_size").use { c -> if (c.moveToFirst()) c.getLong(0) else 0L }
        pages * pageSize
    }.getOrDefault(0L)

    /** Размер БД: максимум из логического и суммы файлов vpod.db/-wal/-shm. */
    fun databaseSizeBytes(): Long = maxOf(logicalSizeBytes(), fileSizeProvider?.invoke() ?: 0L)

    suspend fun debugStats(hostId: String? = null): DebugStats {
        val d = db.debugDao()
        val tables = listOf(
            DebugTableStat("hosts", d.countHosts()),
            DebugTableStat("host_capabilities", d.countHostCapabilities()),
            DebugTableStat("metric_def", d.countMetricDef()),
            DebugTableStat("entity", d.countEntity()),
            DebugTableStat("vm_snapshot", d.countVmSnapshot()),
            DebugTableStat("datastore_snapshot", d.countDatastoreSnapshot()),
            DebugTableStat("network_snapshot", d.countNetworkSnapshot()),
            DebugTableStat("sensor_snapshot", d.countSensorSnapshot()),
            DebugTableStat("metric_sample", d.countMetricSample()),
            DebugTableStat("metric_rollup_5m", d.countRollup5m()),
            DebugTableStat("metric_rollup_1h", d.countRollup1h()),
            DebugTableStat("event", d.countEvent()),
            DebugTableStat("task", d.countTask()),
            DebugTableStat("alert_rule", d.countAlertRule()),
            DebugTableStat("alert_event", d.countAlertEvent()),
            DebugTableStat("audit_log", d.countAuditLog()),
            DebugTableStat("poll_state", d.countPollState()),
            DebugTableStat("raw_payload", d.countRawPayload()),
            DebugTableStat("maintenance_state", d.countMaintenanceState()),
        )
        val mins = listOfNotNull(
            d.minSampleTs(), d.min5mTs(), d.min1hTs(), d.minEventTs(), d.minTaskTs(),
            d.minAuditTs(), d.minRawTs(), d.minHostCreatedAt(),
        )
        val maxs = listOfNotNull(
            d.maxSampleTs(), d.max5mTs(), d.max1hTs(), d.maxEventTs(), d.maxTaskTs(),
            d.maxAuditTs(), d.maxRawTs(), d.maxHostSuccessAt(),
        )
        val m = db.maintenanceDao().get()
        val states = db.pollStateDao().getAll()
        return DebugStats(
            dbSizeBytes = databaseSizeBytes(),
            dbLogicalBytes = logicalSizeBytes(),
            tables = tables,
            oldestTs = mins.minOrNull(),
            newestTs = maxs.maxOrNull(),
            lastPollAt = states.mapNotNull { it.lastPollAt }.maxOrNull(),
            lastDownsampleAt = m?.lastDownsampleAt,
            lastRetentionAt = m?.lastRetentionAt,
            lastSizeCheckAt = m?.lastSizeCheckAt,
            trimmedBySizeLimit = (m?.trimmedBySizeLimit ?: 0) != 0,
            seriesCount = d.countSeries(),
            seriesCountForHost = hostId?.let { d.countSeriesForHost(it) },
            pollStates = states,
        )
    }

    /** MoRef хоста (HostSystem) — нужен для entity и querySeries. */
    suspend fun hostSystemMor(hostId: String): String? =
        db.entityDao().list(hostId, EntityTypes.HOST_SYSTEM).firstOrNull()?.morId

    /** Имя ВМ по MoRef (entity, этап 7 — заголовок карточки и графиков ВМ). */
    suspend fun vmName(hostId: String, morId: String): String? =
        db.entityDao().list(hostId, EntityTypes.VIRTUAL_MACHINE)
            .firstOrNull { it.morId == morId }?.name

    /** Имена всех сущностей хоста по entity.id (этап 8 — подписи срабатываний алертов). */
    suspend fun entityNames(hostId: String): Map<Long, String> =
        db.entityDao().listAll(hostId).associate { it.id to it.name }

    // ------------------------------------------------- этап 7: ВМ, события, датчики

    /** ВМ хоста для сбора метрик (poweredOn фильтруется вызывающим). */
    suspend fun vmPerfTargets(hostId: String): List<VmPerfTarget> {
        val entities = db.entityDao().list(hostId, EntityTypes.VIRTUAL_MACHINE).associateBy { it.id }
        return db.snapshotDao().listVms(hostId).mapNotNull { s ->
            val e = entities[s.entityId] ?: return@mapNotNull null
            VmPerfTarget(morId = e.morId, name = e.name, powerState = s.powerState)
        }
    }

    /** Карточка ВМ: снимок, quickStats из rawJson, последние значения и серии за час. */
    suspend fun vmDetail(hostId: String, morId: String, windowMs: Long = 3_600_000L): VmDetailData? {
        val host = db.hostDao().get(hostId) ?: return null
        val entity = db.entityDao().list(hostId, EntityTypes.VIRTUAL_MACHINE)
            .firstOrNull { it.morId == morId } ?: return null
        val snap = db.snapshotDao().getVm(entity.id) ?: return null
        val raw = runCatching { json.decodeFromString(VmDto.serializer(), snap.rawJson) }.getOrNull()
        val now = clock()
        val from = now - windowMs
        suspend fun last(key: String): Double? =
            db.metricSampleDao().lastValue(hostId, EntityTypes.VIRTUAL_MACHINE, morId, key)
        suspend fun series(key: String): List<SamplePoint> =
            runCatching { querySeries(hostId, EntityTypes.VIRTUAL_MACHINE, morId, key, from, now).points }
                .getOrDefault(emptyList())
        return VmDetailData(
            entityId = entity.id,
            morId = morId,
            name = entity.name,
            powerState = snap.powerState,
            connectionState = snap.connectionState,
            numCpu = snap.numCpu,
            memoryMB = snap.memoryMB,
            guestFullName = snap.guestFullName,
            toolsStatus = snap.toolsStatus,
            guestIp = snap.guestIp,
            hostMor = snap.hostMor,
            snapshotCount = snap.snapshotCount,
            cpuMhz = raw?.cpuUsageMhz,
            memUsageMb = raw?.memoryUsageMb,
            cpuPct = last("cpu.usage.average"),
            memPct = last("mem.usage.average"),
            diskPct = last("disk.usage.average"),
            netKbps = last("net.usage.average"),
            cpuSeries = series("cpu.usage.average"),
            memSeries = series("mem.usage.average"),
            netSeries = series("net.usage.average"),
            diskSeries = series("disk.usage.average"),
            hostAlias = host.alias,
            hostUrl = host.url,
            stale = MonitorPolicy.isStale(now, host.lastSuccessAt, host.pollIntervalSec),
            lastSuccessAt = host.lastSuccessAt,
        )
    }

    /** Лента событий хоста (свежие сверху) с именами ВМ из entity. */
    suspend fun events(hostId: String, limit: Int = 200): List<EventRowData> {
        val vmNames = db.entityDao().list(hostId, EntityTypes.VIRTUAL_MACHINE).associate { it.morId to it.name }
        return db.eventDao().recent(hostId, limit).map { e ->
            EventRowData(
                eventKey = e.eventKey,
                ts = e.ts,
                type = e.type,
                severity = e.severity,
                message = e.message,
                vmMor = e.vmMor,
                vmName = e.vmMor?.let { vmNames[it] },
                userName = e.userName,
            )
        }
    }

    /** Лента задач хоста (свежие сверху). */
    suspend fun tasks(hostId: String, limit: Int = 100): List<TaskRowData> =
        db.taskDao().recent(hostId, limit).map {
            TaskRowData(
                taskKey = it.taskKey,
                ts = it.ts,
                description = it.description,
                state = it.state,
                progress = it.progress,
                errorMsg = it.errorMsg,
            )
        }

    /** Датчики оборудования хоста (sensor_snapshot). */
    suspend fun sensors(hostId: String): List<SensorRowData> =
        db.snapshotDao().listSensors(hostId).map {
            SensorRowData(
                sensorId = it.sensorId,
                name = it.name,
                sensorType = it.sensorType,
                value = it.value,
                unit = it.unit,
                status = it.status,
            )
        }

    // ------------------------------------------------- этап 5: данные для UI

    /** Последние значения ключевых метрик хоста + агрегаты по хранилищам и ВМ (Room). */
    suspend fun hostMetrics(hostId: String): HostMetrics {
        val mor = hostSystemMor(hostId)
        suspend fun last(key: String): Double? =
            if (mor == null) null else db.metricSampleDao().lastValue(hostId, EntityTypes.HOST_SYSTEM, mor, key)
        val datastores = db.snapshotDao().listDatastores(hostId)
        val total = datastores.sumOf { it.capacityBytes }
        val free = datastores.sumOf { it.freeBytes }
        val vms = db.snapshotDao().listVms(hostId)
        return HostMetrics(
            cpuPct = last("cpu.usage.average"),
            memPct = last("mem.usage.average"),
            uptimeSec = last("sys.uptime.latest"),
            diskPct = if (total > 0) (total - free).coerceAtLeast(0) * 100.0 / total else null,
            datastoreTotalBytes = total,
            datastoreFreeBytes = free,
            vmsTotal = vms.size,
            vmsRunning = vms.count { it.powerState.equals("poweredOn", ignoreCase = true) },
        )
    }

    /** Обзор хоста для карточки списка «Хосты»; null — хоста нет в БД. */
    suspend fun hostOverview(hostId: String): HostOverview? {
        val host = db.hostDao().get(hostId) ?: return null
        val now = clock()
        return HostOverview(
            host = host,
            poll = db.pollStateDao().get(hostId),
            stale = MonitorPolicy.isStale(now, host.lastSuccessAt, host.pollIntervalSec),
            metrics = hostMetrics(hostId),
        )
    }

    /** Обзоры всех хостов (порядок — createdAt). */
    suspend fun hostOverviews(): List<HostOverview> =
        db.hostDao().getAll().mapNotNull { hostOverview(it.id) }

    /**
     * Данные дашборда хоста из Room: метрики, ВМ, хранилища и серии за окно
     * (по умолчанию час) для спарклайнов. Сеть не используется.
     */
    suspend fun hostDashboard(hostId: String, windowMs: Long = 3_600_000L): HostDashboardData {
        val host = db.hostDao().get(hostId)
        val poll = db.pollStateDao().get(hostId)
        val now = clock()
        val metrics = hostMetrics(hostId)
        val vmEntities = db.entityDao().list(hostId, EntityTypes.VIRTUAL_MACHINE).associateBy { it.id }
        val vms = db.snapshotDao().listVms(hostId).mapNotNull { s ->
            val e = vmEntities[s.entityId] ?: return@mapNotNull null
            VmRowData(
                entityId = s.entityId,
                morId = e.morId,
                name = e.name,
                powerState = s.powerState,
                numCpu = s.numCpu,
                memoryMB = s.memoryMB,
                guestFullName = s.guestFullName,
                toolsStatus = s.toolsStatus,
                guestIp = s.guestIp,
                snapshotCount = s.snapshotCount,
            )
        }
        val dsEntities = db.entityDao().list(hostId, EntityTypes.DATASTORE).associateBy { it.id }
        val datastores = db.snapshotDao().listDatastores(hostId).map { s ->
            DatastoreRowData(
                entityId = s.entityId,
                name = dsEntities[s.entityId]?.name ?: "datastore-${s.entityId}",
                type = s.type,
                capacityBytes = s.capacityBytes,
                freeBytes = s.freeBytes,
                accessible = s.accessible != 0,
            )
        }
        val mor = hostSystemMor(hostId)
        val from = now - windowMs
        suspend fun series(key: String): List<SamplePoint> =
            if (mor == null) {
                emptyList()
            } else {
                runCatching { querySeries(hostId, EntityTypes.HOST_SYSTEM, mor, key, from, now).points }
                    .getOrDefault(emptyList())
            }
        // Этап 15: лицензия из host_capabilities и сеть из network_snapshot.
        val license = runCatching {
            val cap = db.capabilityDao().get(hostId) ?: return@runCatching null
            val root = json.parseToJsonElement(cap.json).jsonObject
            val licObj = root["license"] as? JsonObject ?: return@runCatching null
            json.decodeFromJsonElement(LicenseInfoDto.serializer(), licObj)
        }.getOrNull()
        val networks = runCatching {
            val pnics = ArrayList<PnicDto>()
            val vnics = ArrayList<VnicDto>()
            val vswitches = ArrayList<VswitchDto>()
            for (n in db.snapshotDao().listNetworks(hostId)) {
                runCatching {
                    when (n.kind) {
                        "pnic" -> pnics += json.decodeFromString(PnicDto.serializer(), n.json)
                        "vnic" -> vnics += json.decodeFromString(VnicDto.serializer(), n.json)
                        "vswitch" -> vswitches += json.decodeFromString(VswitchDto.serializer(), n.json)
                    }
                }
            }
            NetworkData(pnics, vnics, vswitches)
        }.getOrDefault(NetworkData())
        return HostDashboardData(
            host = host,
            poll = poll,
            stale = MonitorPolicy.isStale(
                now,
                host?.lastSuccessAt,
                host?.pollIntervalSec ?: MonitorPolicy.DEFAULT_POLL_INTERVAL_SEC,
            ),
            metrics = metrics,
            vms = vms,
            datastores = datastores,
            cpuSeries = series("cpu.usage.average"),
            memSeries = series("mem.usage.average"),
            netSeries = series("net.usage.average"),
            diskSeries = series("disk.usage.average"),
            license = license,
            networks = networks,
            netRxSeries = series("net.received.average"),
            netTxSeries = series("net.transmitted.average"),
        )
    }

    /** Сводка по хосту из Room: счётчики таблиц, свежесть, ошибка/backoff, размер БД. */
    suspend fun summary(hostId: String): DbSummary {
        val host = db.hostDao().get(hostId)
        val stats = debugStats(hostId)
        val poll = stats.pollStates.firstOrNull { it.hostId == hostId }
        val now = clock()
        val interval = host?.pollIntervalSec ?: MonitorPolicy.DEFAULT_POLL_INTERVAL_SEC
        fun rows(table: String): Long = stats.tables.firstOrNull { it.table == table }?.rows ?: 0L
        return DbSummary(
            hostId = hostId,
            hostUrl = host?.url,
            productVersion = host?.productVersion,
            build = host?.build,
            apiVersion = host?.apiVersion,
            vms = rows("vm_snapshot").toInt(),
            datastores = rows("datastore_snapshot").toInt(),
            events = rows("event").toInt(),
            sensors = rows("sensor_snapshot").toInt(),
            samples = rows("metric_sample"),
            rollup5m = rows("metric_rollup_5m"),
            rollup1h = rows("metric_rollup_1h"),
            series = stats.seriesCountForHost ?: 0L,
            lastSuccessAt = host?.lastSuccessAt,
            lastPollAt = poll?.lastPollAt ?: stats.lastPollAt,
            lastErrorCode = host?.lastErrorCode,
            stale = MonitorPolicy.isStale(now, host?.lastSuccessAt, interval),
            failCount = poll?.failCount ?: 0,
            backoffUntil = poll?.backoffUntil?.takeIf { it > 0 },
            dbSizeBytes = stats.dbSizeBytes,
            lastDownsampleAt = stats.lastDownsampleAt,
        )
    }
}
