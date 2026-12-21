package app.vpod.console.ui

import app.vpod.console.data.EventRowData
import app.vpod.console.data.SensorRowData
import app.vpod.console.data.TaskRowData
import app.vpod.console.data.VmDetailData
import app.vpod.console.data.db.SamplePoint
import java.util.Locale
import kotlin.math.abs

/** Карточка ВМ (этап 7): снимок, tools, IP, снапшоты, хост, потребление и серии за час. */
data class VmDetailUi(
    val hostId: String,
    val morId: String,
    val found: Boolean = false,
    val loading: Boolean = false,
    val refreshing: Boolean = false,
    val name: String = "",
    val powerState: String = "",
    val connectionState: String = "",
    val numCpu: Int? = null,
    val memoryMB: Long? = null,
    val guestFullName: String = "",
    val toolsStatus: String = "",
    val guestIp: String? = null,
    val hostTitle: String = "",
    val snapshotCount: Int? = null,
    val cpuMhz: Double? = null,
    val memUsageMb: Double? = null,
    val cpuPct: Double? = null,
    val memPct: Double? = null,
    val diskPct: Double? = null,
    val netKbps: Double? = null,
    val cpuSeries: List<SamplePoint> = emptyList(),
    val memSeries: List<SamplePoint> = emptyList(),
    val netSeries: List<SamplePoint> = emptyList(),
    val diskSeries: List<SamplePoint> = emptyList(),
    val connected: Boolean = false,
    val stale: Boolean = false,
    val lastSuccessAt: Long? = null,
    /** Идёт подключение к ESXi / первый опрос после подключения. */
    val connecting: Boolean = false,
) {
    val isRunning: Boolean get() = powerState.equals("poweredOn", ignoreCase = true)
    val isSuspended: Boolean get() = powerState.equals("suspended", ignoreCase = true)
    val isStopped: Boolean get() = !isRunning && !isSuspended
    val hasMetrics: Boolean
        get() = cpuPct != null || memPct != null || diskPct != null || netKbps != null ||
            cpuSeries.isNotEmpty() || memSeries.isNotEmpty() || netSeries.isNotEmpty() || diskSeries.isNotEmpty()
}

/** Событие ленты (этап 7). */
data class EventRowUi(
    val eventKey: String,
    val ts: Long,
    val type: String,
    val severity: Stage7Math.Severity,
    val message: String,
    val vmMor: String?,
    val vmName: String?,
    val userName: String,
)

/** Задача ленты (этап 7). */
data class TaskRowUi(
    val taskKey: String,
    val ts: Long,
    val description: String,
    val state: Stage7Math.TaskState,
    val rawState: String,
    val progress: Int?,
    val errorMsg: String?,
)

/** Датчик оборудования (этап 7). */
data class SensorRowUi(
    val sensorId: String,
    val name: String,
    val sensorType: String,
    val value: Double?,
    val unit: String,
    val status: String,
    val health: Stage7Math.HealthKind,
)

/** Состояние экрана «События и задачи» (этап 7). */
data class EventsUi(
    val hostId: String,
    val found: Boolean = false,
    val loading: Boolean = false,
    val refreshing: Boolean = false,
    val title: String = "",
    val events: List<EventRowUi> = emptyList(),
    val tasks: List<TaskRowUi> = emptyList(),
    val filter: Stage7Math.EventFilter = Stage7Math.EventFilter.ALL,
    val query: String = "",
    val stale: Boolean = false,
    val lastSuccessAt: Long? = null,
    val connected: Boolean = false,
)

/** Состояние экрана «Датчики оборудования» (этап 7). */
data class SensorsUi(
    val hostId: String,
    val found: Boolean = false,
    val loading: Boolean = false,
    val refreshing: Boolean = false,
    val title: String = "",
    val sensors: List<SensorRowUi> = emptyList(),
    val stale: Boolean = false,
    val lastSuccessAt: Long? = null,
    val connected: Boolean = false,
)

/**
 * Чистые функции этапа 7 (JVM-тестируемые): состояние VMware Tools, важность
 * и фильтрация событий, состояние задач, статусы и единицы датчиков,
 * преобразование данных Room в UI-модели.
 */
object Stage7Math {

    enum class ToolsState { OK, OLD, NOT_RUNNING, NOT_INSTALLED, UNMANAGED, UNKNOWN }

    enum class Severity { ERROR, WARNING, INFO }

    enum class EventFilter { ALL, ERROR, WARNING, INFO }

    enum class HealthKind { OK, WARNING, CRITICAL, UNKNOWN }

    enum class TaskState { SUCCESS, ERROR, RUNNING, QUEUED, UNKNOWN }

    /** VMware Tools: toolsOk/toolsOld/toolsNotRunning/toolsNotInstalled/toolsUnmanaged. */
    fun toolsState(status: String): ToolsState = when (status.trim().lowercase(Locale.ROOT)) {
        "toolsok" -> ToolsState.OK
        "toolsold" -> ToolsState.OLD
        "toolsnotrunning" -> ToolsState.NOT_RUNNING
        "toolsnotinstalled" -> ToolsState.NOT_INSTALLED
        "toolsunmanaged" -> ToolsState.UNMANAGED
        else -> ToolsState.UNKNOWN
    }

    /** Важность события ядра (info/warning/error); неизвестное считается info. */
    fun severityOf(raw: String): Severity = when (raw.trim().lowercase(Locale.ROOT)) {
        "error", "critical", "fatal" -> Severity.ERROR
        "warning", "warn" -> Severity.WARNING
        else -> Severity.INFO
    }

    /** Фильтр по важности + поиск по сообщению/типу/ВМ/пользователю (регистр не важен). */
    fun filterEvents(events: List<EventRowUi>, filter: EventFilter, query: String): List<EventRowUi> {
        val q = query.trim().lowercase(Locale.ROOT)
        return events.filter { e ->
            val sevOk = when (filter) {
                EventFilter.ALL -> true
                EventFilter.ERROR -> e.severity == Severity.ERROR
                EventFilter.WARNING -> e.severity == Severity.WARNING
                EventFilter.INFO -> e.severity == Severity.INFO
            }
            if (!sevOk) return@filter false
            if (q.isEmpty()) return@filter true
            e.message.lowercase(Locale.ROOT).contains(q) ||
                e.type.lowercase(Locale.ROOT).contains(q) ||
                (e.vmName?.lowercase(Locale.ROOT)?.contains(q) == true) ||
                e.userName.lowercase(Locale.ROOT).contains(q)
        }
    }

    /** Статус датчика vSphere (Green/Yellow/Red или OK/Warning/Critical). */
    fun healthKind(status: String): HealthKind = when (status.trim().lowercase(Locale.ROOT)) {
        "green", "ok", "normal" -> HealthKind.OK
        "yellow", "warning" -> HealthKind.WARNING
        "red", "critical", "fatal" -> HealthKind.CRITICAL
        else -> HealthKind.UNKNOWN
    }

    /** Состояние задачи vSphere (TaskInfoState: success/error/running/queued). */
    fun taskState(state: String): TaskState = when (state.trim().lowercase(Locale.ROOT)) {
        "success" -> TaskState.SUCCESS
        "error" -> TaskState.ERROR
        "running" -> TaskState.RUNNING
        "queued" -> TaskState.QUEUED
        else -> TaskState.UNKNOWN
    }

    /** Датчики: по типу, затем по имени (без учёта регистра), затем по id. */
    fun sortSensors(sensors: List<SensorRowUi>): List<SensorRowUi> = sensors.sortedWith(
        compareBy(
            { it.sensorType.lowercase(Locale.ROOT) },
            { it.name.lowercase(Locale.ROOT) },
            { it.sensorId },
        ),
    )

    /** Единица датчика vSphere (BaseUnits) → компактная запись. */
    fun normalizeSensorUnit(unit: String): String {
        val u = unit.trim()
        if (u.isEmpty()) return ""
        return when (u.lowercase(Locale.ROOT)) {
            "degrees c", "degree c", "deg c", "c", "celsius" -> "°C"
            "degrees f", "degree f", "deg f", "f", "fahrenheit" -> "°F"
            "percent", "%" -> "%"
            "rpm", "revolutions per minute" -> "rpm"
            "volts", "volt", "v" -> "V"
            "watts", "watt", "w" -> "W"
            "amps", "amp", "a", "amperes" -> "A"
            "hertz", "hz" -> "Hz"
            "megahertz", "mhz" -> "MHz"
            "bytes" -> "B"
            "kilobytes", "kb" -> "KB"
            "megabytes", "mb" -> "MB"
            "joules", "j" -> "J"
            "watts per square meter", "w/m2" -> "W/m²"
            else -> u
        }
    }

    /** Значение датчика с единицей: «45 °C», «3200 rpm», «12%»; null/NaN → «—». */
    fun formatSensorValue(value: Double?, unit: String): String {
        if (value == null || value.isNaN() || value.isInfinite()) return "—"
        val rounded = Math.round(value * 100.0) / 100.0
        val num = if (abs(rounded - Math.rint(rounded)) < 1e-6) {
            String.format(Locale.US, "%.0f", rounded)
        } else {
            String.format(Locale.US, "%.2f", rounded).trimEnd('0').trimEnd('.')
        }
        val u = normalizeSensorUnit(unit)
        return when {
            u.isEmpty() -> num
            u == "%" -> "$num%"
            else -> "$num $u"
        }
    }

    /** Время события/задачи: «dd.MM HH:mm:ss» (локальное время). */
    fun formatEventTime(tsMs: Long): String = GraphMath.formatPointTime(tsMs, 24 * 3_600_000L)

    /** Сводка по датчикам для заголовка экрана. */
    data class SensorSummary(val total: Int, val ok: Int, val warning: Int, val critical: Int)

    fun sensorSummary(sensors: List<SensorRowUi>): SensorSummary = SensorSummary(
        total = sensors.size,
        ok = sensors.count { it.health == HealthKind.OK },
        warning = sensors.count { it.health == HealthKind.WARNING },
        critical = sensors.count { it.health == HealthKind.CRITICAL },
    )

    fun toVmDetailUi(
        data: VmDetailData,
        hostId: String,
        connected: Boolean,
        refreshing: Boolean,
        connecting: Boolean = false,
    ): VmDetailUi = VmDetailUi(
        hostId = hostId,
        morId = data.morId,
        found = true,
        loading = false,
        refreshing = refreshing,
        name = data.name,
        powerState = data.powerState,
        connectionState = data.connectionState,
        numCpu = data.numCpu,
        memoryMB = data.memoryMB,
        guestFullName = data.guestFullName,
        toolsStatus = data.toolsStatus,
        guestIp = data.guestIp,
        hostTitle = DashboardMath.hostTitle(data.hostAlias, data.hostUrl),
        snapshotCount = data.snapshotCount,
        cpuMhz = data.cpuMhz,
        memUsageMb = data.memUsageMb,
        cpuPct = DashboardMath.clampPct(data.cpuPct),
        memPct = DashboardMath.clampPct(data.memPct),
        diskPct = DashboardMath.clampPct(data.diskPct),
        netKbps = data.netKbps,
        cpuSeries = data.cpuSeries,
        memSeries = data.memSeries,
        netSeries = data.netSeries,
        diskSeries = data.diskSeries,
        connected = connected,
        stale = data.stale,
        lastSuccessAt = data.lastSuccessAt,
        connecting = connecting,
    )

    fun toEventRowUi(e: EventRowData): EventRowUi = EventRowUi(
        eventKey = e.eventKey,
        ts = e.ts,
        type = e.type,
        severity = severityOf(e.severity),
        message = e.message,
        vmMor = e.vmMor,
        vmName = e.vmName,
        userName = e.userName,
    )

    fun toTaskRowUi(t: TaskRowData): TaskRowUi = TaskRowUi(
        taskKey = t.taskKey,
        ts = t.ts,
        description = t.description,
        state = taskState(t.state),
        rawState = t.state,
        progress = t.progress?.coerceIn(0, 100),
        errorMsg = t.errorMsg?.takeIf { it.isNotBlank() },
    )

    fun toSensorRowUi(s: SensorRowData): SensorRowUi = SensorRowUi(
        sensorId = s.sensorId,
        name = s.name,
        sensorType = s.sensorType,
        value = s.value,
        unit = s.unit,
        status = s.status,
        health = healthKind(s.status),
    )
}
