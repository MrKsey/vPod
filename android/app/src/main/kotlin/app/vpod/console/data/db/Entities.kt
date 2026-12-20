package app.vpod.console.data.db

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import kotlinx.serialization.Serializable

// Схема vpod.db, v1 (Приложение Е.2): 18 таблиц.
// Схема v2 добавляет maintenance_state (служебные отметки обслуживания БД).
// Схема v3 добавляет hosts.user (логин для фонового восстановления сессии).
// Суррогатные ключи metric_def.id и entity.id — INTEGER PRIMARY KEY AUTOINCREMENT.
// Таблицы metric_sample, metric_rollup_5m, metric_rollup_1h, event, task создаются
// как WITHOUT ROWID (см. AppDatabase.CALLBACK: Room сам WITHOUT ROWID не умеет).

/** hosts — известные хосты. id — стабильный идентификатор (hostKey или hostKey#pin8). */
@Entity(tableName = "hosts")
@Serializable
data class HostEntity(
    @PrimaryKey val id: String,
    val alias: String = "",
    val url: String = "",
    // Логин ESXi (не секрет): нужен фоновому опросу для session.connect.
    // Пароль хранится только в vpod_secure (EncryptedSharedPreferences).
    val user: String = "",
    val apiVersion: String? = null,
    val productVersion: String? = null,
    val build: String? = null,
    val isFree: Int? = null,
    val role: String? = null,
    val canWriteApi: Int? = null,
    val sshEnabled: Int? = null,
    val tlsMode: String? = null,
    val pinSha256: String? = null,
    val pollIntervalSec: Int = 60,
    val createdAt: Long = 0,
    val lastConnectedAt: Long? = null,
    val lastSuccessAt: Long? = null,
    val lastErrorCode: String? = null,
    val enabled: Int = 1,
    // v4: акцентный цвет карточки (индекс палитры 0..15, -1 — по умолчанию)
    // и порядок карточки на главном экране (перетаскивание).
    val accentColor: Int = -1,
    val sortOrder: Int = 0,
    // v4: последний host.summary (hardware) и runtime.inMaintenanceMode.
    val vendor: String? = null,
    val model: String? = null,
    val cpuModel: String? = null,
    val cpuMhz: Double? = null,
    val numCpuCores: Int? = null,
    val numCpuThreads: Int? = null,
    val numNics: Int? = null,
    val inMaintenanceMode: Int? = null,
    // v5: объём ОЗУ хоста (host.summary hardware.memorySizeBytes).
    val memorySizeBytes: Long? = null,
)

/** host_capabilities — JSON результата caps.detect (+ license.info), время определения. */
@Entity(
    tableName = "host_capabilities",
    foreignKeys = [
        ForeignKey(
            entity = HostEntity::class,
            parentColumns = ["id"],
            childColumns = ["hostId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
)
@Serializable
data class HostCapabilityEntity(
    @PrimaryKey val hostId: String,
    val json: String,
    val detectedAt: Long,
)

/** metric_def — справочник метрик (без дублей: UNIQUE(hostId, entityType, metricKey)). */
@Entity(
    tableName = "metric_def",
    foreignKeys = [
        ForeignKey(
            entity = HostEntity::class,
            parentColumns = ["id"],
            childColumns = ["hostId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["hostId", "entityType", "metricKey"], unique = true),
        Index(value = ["hostId", "metricKey"]),
    ],
)
@Serializable
data class MetricDefEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val hostId: String,
    val entityType: String,
    val metricKey: String,
    val unit: String,
    val firstSeenAt: Long,
    val lastSeenAt: Long,
    val isAvailable: Int = 1,
)

/** entity — справочник сущностей хоста (HostSystem, VirtualMachine, Datastore, …). */
@Entity(
    tableName = "entity",
    foreignKeys = [
        ForeignKey(
            entity = HostEntity::class,
            parentColumns = ["id"],
            childColumns = ["hostId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index(value = ["hostId", "entityType", "morId"], unique = true)],
)
@Serializable
data class EntityEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val hostId: String,
    val entityType: String,
    val morId: String,
    val name: String,
    val lastSeenAt: Long,
    val missingSince: Long? = null,
)

/** vm_snapshot — последний снимок ВМ (1:1 к entity). */
@Entity(
    tableName = "vm_snapshot",
    foreignKeys = [
        ForeignKey(
            entity = EntityEntity::class,
            parentColumns = ["id"],
            childColumns = ["entityId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
)
@Serializable
data class VmSnapshotEntity(
    @PrimaryKey val entityId: Long,
    val powerState: String,
    val numCpu: Int?,
    val memoryMB: Long?,
    val guestFullName: String,
    val toolsStatus: String,
    val guestIp: String?,
    val hostMor: String?,
    val connectionState: String,
    val snapshotCount: Int?,
    val rawJson: String,
)

/** datastore_snapshot — последний снимок хранилища (1:1 к entity). */
@Entity(
    tableName = "datastore_snapshot",
    foreignKeys = [
        ForeignKey(
            entity = EntityEntity::class,
            parentColumns = ["id"],
            childColumns = ["entityId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
)
@Serializable
data class DatastoreSnapshotEntity(
    @PrimaryKey val entityId: Long,
    val type: String,
    val capacityBytes: Long,
    val freeBytes: Long,
    val accessible: Int,
)

/** network_snapshot — pnic / vnic / vswitch в виде JSON (1:1 к entity). */
@Entity(
    tableName = "network_snapshot",
    foreignKeys = [
        ForeignKey(
            entity = EntityEntity::class,
            parentColumns = ["id"],
            childColumns = ["entityId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
)
@Serializable
data class NetworkSnapshotEntity(
    @PrimaryKey val entityId: Long,
    val kind: String,
    val json: String,
)

/** sensor_snapshot — последнее значение датчика IPMI (1:1 к entity). */
@Entity(
    tableName = "sensor_snapshot",
    foreignKeys = [
        ForeignKey(
            entity = EntityEntity::class,
            parentColumns = ["id"],
            childColumns = ["entityId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
)
@Serializable
data class SensorSnapshotEntity(
    @PrimaryKey val entityId: Long,
    val sensorId: String,
    val name: String,
    val sensorType: String,
    val value: Double?,
    val unit: String,
    val status: String,
)

/** metric_sample — сырые сэмплы (WITHOUT ROWID, PK(metricId, entityId, ts)). */
@Entity(
    tableName = "metric_sample",
    primaryKeys = ["metricId", "entityId", "ts"],
    foreignKeys = [
        ForeignKey(
            entity = MetricDefEntity::class,
            parentColumns = ["id"],
            childColumns = ["metricId"],
            onDelete = ForeignKey.CASCADE,
        ),
        ForeignKey(
            entity = EntityEntity::class,
            parentColumns = ["id"],
            childColumns = ["entityId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index(value = ["entityId"])],
)
@Serializable
data class MetricSampleEntity(
    val metricId: Long,
    val entityId: Long,
    val ts: Long,
    val value: Double,
)

/** metric_rollup_5m — 5-минутные агрегаты (AVG/MIN/MAX/COUNT), WITHOUT ROWID. */
@Entity(
    tableName = "metric_rollup_5m",
    primaryKeys = ["metricId", "entityId", "ts"],
    foreignKeys = [
        ForeignKey(
            entity = MetricDefEntity::class,
            parentColumns = ["id"],
            childColumns = ["metricId"],
            onDelete = ForeignKey.CASCADE,
        ),
        ForeignKey(
            entity = EntityEntity::class,
            parentColumns = ["id"],
            childColumns = ["entityId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index(value = ["entityId"])],
)
@Serializable
data class MetricRollup5mEntity(
    val metricId: Long,
    val entityId: Long,
    val ts: Long,
    val valueAvg: Double,
    val valueMin: Double,
    val valueMax: Double,
    val sampleCount: Int,
)

/** metric_rollup_1h — часовые агрегаты (взвешенное среднее из 5m), WITHOUT ROWID. */
@Entity(
    tableName = "metric_rollup_1h",
    primaryKeys = ["metricId", "entityId", "ts"],
    foreignKeys = [
        ForeignKey(
            entity = MetricDefEntity::class,
            parentColumns = ["id"],
            childColumns = ["metricId"],
            onDelete = ForeignKey.CASCADE,
        ),
        ForeignKey(
            entity = EntityEntity::class,
            parentColumns = ["id"],
            childColumns = ["entityId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index(value = ["entityId"])],
)
@Serializable
data class MetricRollup1hEntity(
    val metricId: Long,
    val entityId: Long,
    val ts: Long,
    val valueAvg: Double,
    val valueMin: Double,
    val valueMax: Double,
    val sampleCount: Int,
)

/** event — события хоста (PK(hostId, eventKey), WITHOUT ROWID). */
@Entity(
    tableName = "event",
    primaryKeys = ["hostId", "eventKey"],
    foreignKeys = [
        ForeignKey(
            entity = HostEntity::class,
            parentColumns = ["id"],
            childColumns = ["hostId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index(value = ["hostId", "ts"], orders = [Index.Order.ASC, Index.Order.DESC])],
)
@Serializable
data class EventEntity(
    val hostId: String,
    val eventKey: String,
    val ts: Long,
    val type: String,
    val severity: String,
    val message: String,
    val vmMor: String?,
    val userName: String,
)

/** task — задачи хоста (PK(hostId, taskKey), WITHOUT ROWID). */
@Entity(
    tableName = "task",
    primaryKeys = ["hostId", "taskKey"],
    foreignKeys = [
        ForeignKey(
            entity = HostEntity::class,
            parentColumns = ["id"],
            childColumns = ["hostId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index(value = ["hostId", "ts"], orders = [Index.Order.ASC, Index.Order.DESC])],
)
@Serializable
data class TaskEntity(
    val hostId: String,
    val taskKey: String,
    val ts: Long,
    val description: String,
    val state: String,
    val progress: Int?,
    val errorMsg: String?,
)

/** alert_rule — правила алертов (используются начиная с этапа 8). */
@Entity(
    tableName = "alert_rule",
    foreignKeys = [
        ForeignKey(
            entity = HostEntity::class,
            parentColumns = ["id"],
            childColumns = ["hostId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index(value = ["hostId"])],
)
@Serializable
data class AlertRuleEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val hostId: String?,
    val entityType: String,
    val metricKey: String,
    val comparator: String,
    val threshold: Double,
    val durationSec: Int,
    val severity: String,
    val enabled: Int = 1,
    val createdAt: Long,
)

/** alert_event — срабатывания алертов (используются начиная с этапа 8). */
@Entity(
    tableName = "alert_event",
    foreignKeys = [
        ForeignKey(
            entity = AlertRuleEntity::class,
            parentColumns = ["id"],
            childColumns = ["ruleId"],
            onDelete = ForeignKey.CASCADE,
        ),
        ForeignKey(
            entity = HostEntity::class,
            parentColumns = ["id"],
            childColumns = ["hostId"],
            onDelete = ForeignKey.CASCADE,
        ),
        ForeignKey(
            entity = EntityEntity::class,
            parentColumns = ["id"],
            childColumns = ["entityId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["hostId", "state", "startedAt"]),
        Index(value = ["ruleId"]),
        Index(value = ["entityId"]),
    ],
)
@Serializable
data class AlertEventEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val ruleId: Long,
    val hostId: String?,
    val entityId: Long?,
    val startedAt: Long,
    val resolvedAt: Long?,
    val peakValue: Double?,
    val state: String,
    val notified: Int = 0,
)

/** audit_log — журнал вызовов ядра (без секретов: paramsRedacted). */
@Entity(
    tableName = "audit_log",
    foreignKeys = [
        ForeignKey(
            entity = HostEntity::class,
            parentColumns = ["id"],
            childColumns = ["hostId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index(value = ["hostId", "ts"], orders = [Index.Order.ASC, Index.Order.DESC])],
)
@Serializable
data class AuditLogEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val hostId: String?,
    val ts: Long,
    val channel: String,
    val method: String,
    val paramsRedacted: String,
    val resultCode: String,
    val durationMs: Long,
    val exitCode: Int?,
    val outputTail: String?,
)

/** poll_state — состояние опроса хоста (курсоры инкрементального сбора, backoff). */
@Entity(
    tableName = "poll_state",
    foreignKeys = [
        ForeignKey(
            entity = HostEntity::class,
            parentColumns = ["id"],
            childColumns = ["hostId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
)
@Serializable
data class PollStateEntity(
    @PrimaryKey val hostId: String,
    val lastPollAt: Long?,
    val lastEventKey: String?,
    val lastPerfTs: Long?,
    val lastInventoryAt: Long?,
    val failCount: Int = 0,
    val backoffUntil: Long?,
)

/** raw_payload — сырые ответы API (для отладки, ретеншен 7 дней). */
@Entity(
    tableName = "raw_payload",
    foreignKeys = [
        ForeignKey(
            entity = HostEntity::class,
            parentColumns = ["id"],
            childColumns = ["hostId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index(value = ["hostId", "ts"], orders = [Index.Order.ASC, Index.Order.DESC])],
)
@Serializable
data class RawPayloadEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val hostId: String,
    val ts: Long,
    val method: String,
    val json: String,
)

/** maintenance_state (v2) — служебные отметки обслуживания БД, одна строка id=1. */
@Entity(tableName = "maintenance_state")
@Serializable
data class MaintenanceStateEntity(
    @PrimaryKey val id: Int = 1,
    val lastDownsampleAt: Long? = null,
    val lastRetentionAt: Long? = null,
    val lastSizeCheckAt: Long? = null,
    val dbSizeBytes: Long? = null,
    val trimmedBySizeLimit: Int = 0,
    val lastTrimAt: Long? = null,
)
