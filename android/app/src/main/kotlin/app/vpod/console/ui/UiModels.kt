package app.vpod.console.ui

import app.vpod.console.core.LicenseInfoDto
import app.vpod.console.data.DbSummary
import app.vpod.console.data.HostDashboardData
import app.vpod.console.data.HostMetrics
import app.vpod.console.data.HostOverview
import app.vpod.console.data.NetworkData
import app.vpod.console.data.db.SamplePoint
import java.net.URI
import java.util.Locale
import kotlin.math.abs

/** Статус хоста на карточке списка «Хосты» (этап 5). */
enum class HostStatus { OK, STALE, ERROR, DISCONNECTED, DISABLED, NO_DATA, CONNECTING }

/** Карточка хоста в списке «Хосты»: всё из Room (метрики — последние значения). */
data class HostCardUi(
    val hostId: String,
    val title: String,
    val url: String,
    val status: HostStatus,
    val errorCode: String?,
    val productVersion: String?,
    val build: String?,
    val apiVersion: String?,
    val cpuPct: Double?,
    val memPct: Double?,
    val uptimeSec: Double?,
    val datastoreFreeBytes: Long,
    val datastoreTotalBytes: Long,
    val vmsRunning: Int,
    val vmsTotal: Int,
    val lastSuccessAt: Long?,
    val failCount: Int,
    val backoffUntil: Long?,
    val enabled: Boolean,
    // Этап 15: акцентный цвет карточки (индекс палитры 0..15, -1 — по умолчанию).
    val accentColor: Int = -1,
    val connected: Boolean = false,
    /** Идёт подключение к ESXi / первый опрос после подключения (показывается анимацией). */
    val connecting: Boolean = false,
)

/** Фильтр списка ВМ на дашборде. */
enum class VmFilter { ALL, RUNNING, STOPPED, SUSPENDED }

/** Строка списка ВМ дашборда. */
data class VmRowUi(
    val morId: String,
    val name: String,
    val powerState: String,
    val numCpu: Int?,
    val memoryMB: Long?,
    val guestFullName: String,
    val toolsStatus: String,
    val guestIp: String?,
    val snapshotCount: Int?,
) {
    val isRunning: Boolean get() = powerState.equals("poweredOn", ignoreCase = true)
    val isSuspended: Boolean get() = powerState.equals("suspended", ignoreCase = true)
    val isStopped: Boolean get() = !isRunning && !isSuspended
}

/** Строка списка хранилищ дашборда. */
data class DatastoreRowUi(
    val name: String,
    val type: String,
    val capacityBytes: Long,
    val freeBytes: Long,
    val accessible: Boolean,
) {
    val usedPct: Double?
        get() = if (capacityBytes > 0) {
            (capacityBytes - freeBytes).coerceAtLeast(0) * 100.0 / capacityBytes
        } else {
            null
        }
}

/** Части аптайма для локализованной строки (дни/часы/минуты). */
data class UptimeParts(val days: Long, val hours: Long, val minutes: Long)

/** Состояние экрана дашборда хоста (этап 5). */
data class DashboardUi(
    val hostId: String,
    val found: Boolean,
    val title: String = "",
    val url: String = "",
    val productVersion: String? = null,
    val build: String? = null,
    val apiVersion: String? = null,
    val role: String? = null,
    val status: HostStatus = HostStatus.NO_DATA,
    val errorCode: String? = null,
    val failCount: Int = 0,
    val backoffUntil: Long? = null,
    val lastSuccessAt: Long? = null,
    val stale: Boolean = false,
    val connected: Boolean = false,
    val pollingActive: Boolean = false,
    val metrics: HostMetrics = HostMetrics(null, null, null, null, 0, 0, 0, 0),
    val vms: List<VmRowUi> = emptyList(),
    val datastores: List<DatastoreRowUi> = emptyList(),
    val cpuSeries: List<SamplePoint> = emptyList(),
    val memSeries: List<SamplePoint> = emptyList(),
    val netSeries: List<SamplePoint> = emptyList(),
    val diskSeries: List<SamplePoint> = emptyList(),
    val summary: DbSummary? = null,
    val vmQuery: String = "",
    val vmFilter: VmFilter = VmFilter.ALL,
    val refreshing: Boolean = false,
    // Этап 15: Overview (hardware, лицензия, сеть) и раздельные серии сети.
    val vendor: String? = null,
    val model: String? = null,
    val cpuModel: String? = null,
    val cpuMhz: Double? = null,
    val numCpuCores: Int? = null,
    val numCpuThreads: Int? = null,
    val numNics: Int? = null,
    val inMaintenanceMode: Boolean? = null,
    val memorySizeBytes: Long? = null,
    val license: LicenseInfoDto? = null,
    val networks: NetworkData = NetworkData(),
    val netRxSeries: List<SamplePoint> = emptyList(),
    val netTxSeries: List<SamplePoint> = emptyList(),
    val accentColor: Int = -1,
    val hasNetworkData: Boolean = false,
    /** Идёт подключение к ESXi / первый опрос после подключения (показывается анимацией). */
    val connecting: Boolean = false,
)

/**
 * Чистые функции этапа 5 (JVM-тестируемые): статус хоста, фильтрация ВМ,
 * нормализация спарклайнов, проценты и форматирование.
 */
object DashboardMath {

    /** Процент 0..100 или null (нет данных — не ноль, раздел 6 ТЗ). */
    fun clampPct(value: Double?): Double? {
        if (value == null || value.isNaN() || value.isInfinite()) return null
        return value.coerceIn(0.0, 100.0)
    }

    /**
     * Базовый статус хоста: отключён в БД → DISABLED; последняя попытка с ошибкой →
     * ERROR; нет активной сессии (пользователь отключился) → DISCONNECTED;
     * успехов ещё не было → NO_DATA; данные старше 3× интервала → STALE; иначе OK.
     * Активное подключение показывается отдельно (HostCardUi.connecting / withConnecting).
     */
    fun statusOf(
        enabled: Boolean,
        errorCode: String?,
        stale: Boolean,
        hasSuccess: Boolean,
        connected: Boolean = true,
    ): HostStatus = when {
        !enabled -> HostStatus.DISABLED
        !errorCode.isNullOrBlank() -> HostStatus.ERROR
        !connected -> HostStatus.DISCONNECTED
        !hasSuccess -> HostStatus.NO_DATA
        stale -> HostStatus.STALE
        else -> HostStatus.OK
    }

    /** Отображаемое имя хоста: alias, иначе host из URL (без схемы и пути). */
    fun hostTitle(alias: String, url: String): String {
        val a = alias.trim()
        if (a.isNotEmpty()) return a
        val trimmed = url.trim()
        if (trimmed.isEmpty()) return "—"
        return try {
            URI(trimmed).host?.takeIf { it.isNotBlank() } ?: trimmed
        } catch (_: Exception) {
            trimmed
        }
    }

    /** Поиск по имени/гостевой ОС/IP и фильтр по состоянию питания (регистр не важен). */
    fun filterVms(vms: List<VmRowUi>, query: String, filter: VmFilter): List<VmRowUi> {
        val q = query.trim().lowercase(Locale.ROOT)
        return vms.filter { vm ->
            val stateOk = when (filter) {
                VmFilter.ALL -> true
                VmFilter.RUNNING -> vm.isRunning
                VmFilter.STOPPED -> vm.isStopped
                VmFilter.SUSPENDED -> vm.isSuspended
            }
            if (!stateOk) return@filter false
            if (q.isEmpty()) return@filter true
            vm.name.lowercase(Locale.ROOT).contains(q) ||
                vm.guestFullName.lowercase(Locale.ROOT).contains(q) ||
                (vm.guestIp?.lowercase(Locale.ROOT)?.contains(q) == true)
        }
    }

    /**
     * Нормализация точек спарклайна в 0..1 по min/max серии (для Canvas).
     * Плоская серия (max == min) даёт 0.5f; пустая серия — пустой список.
     */
    fun normalizePoints(points: List<SamplePoint>): List<Float> {
        if (points.isEmpty()) return emptyList()
        val values = points.map { it.value }
        val min = values.min()
        val max = values.max()
        val range = max - min
        if (abs(range) < 1e-9) return values.map { 0.5f }
        return values.map { ((it - min) / range).toFloat().coerceIn(0f, 1f) }
    }

    /** Занятость хранилища в процентах (0..100) или null при нулевой ёмкости. */
    fun datastoreUsedPct(capacityBytes: Long, freeBytes: Long): Double? =
        if (capacityBytes > 0) clampPct((capacityBytes - freeBytes).coerceAtLeast(0) * 100.0 / capacityBytes) else null

    /** Средняя занятость дисков по доступным хранилищам (для кольца «Диски»). */
    fun diskUsedPct(datastores: List<DatastoreRowUi>): Double? {
        val total = datastores.filter { it.accessible }.sumOf { it.capacityBytes }
        val free = datastores.filter { it.accessible }.sumOf { it.freeBytes }
        return datastoreUsedPct(total, free)
    }

    /** Аптайм в секундах → дни/часы/минуты; null при отсутствии данных. */
    fun uptimeParts(seconds: Double?): UptimeParts? {
        if (seconds == null || seconds.isNaN() || seconds < 0) return null
        val totalMin = (seconds / 60.0).toLong()
        val days = totalMin / (24 * 60)
        val hours = (totalMin % (24 * 60)) / 60
        val minutes = totalMin % 60
        return UptimeParts(days, hours, minutes)
    }

    /** Размер в человекочитаемом виде (B / KB / MB / GB / TB). */
    fun formatBytes(bytes: Long): String = when {
        bytes < 0 -> "—"
        bytes < 1024 -> "$bytes B"
        bytes < 1024L * 1024 -> String.format(Locale.US, "%.1f KB", bytes / 1024.0)
        bytes < 1024L * 1024 * 1024 -> String.format(Locale.US, "%.1f MB", bytes / 1048576.0)
        bytes < 1024L * 1024 * 1024 * 1024 -> String.format(Locale.US, "%.2f GB", bytes / 1073741824.0)
        else -> String.format(Locale.US, "%.2f TB", bytes / 1099511627776.0)
    }

    /** Процент в строку «12%» или «—» (нет данных — не ноль). */
    fun formatPct(value: Double?): String =
        if (value == null) "—" else "${String.format(Locale.US, "%.0f", value.coerceIn(0.0, 100.0))}%"

    fun toHostCardUi(
        o: HostOverview,
        connected: Boolean = true,
        connecting: Boolean = false,
    ): HostCardUi {
        val h = o.host
        return HostCardUi(
            hostId = h.id,
            title = hostTitle(h.alias, h.url),
            url = h.url,
            status = statusOf(
                enabled = h.enabled != 0,
                errorCode = h.lastErrorCode,
                stale = o.stale,
                hasSuccess = h.lastSuccessAt != null,
                connected = connected,
            ),
            errorCode = h.lastErrorCode,
            productVersion = h.productVersion,
            build = h.build,
            apiVersion = h.apiVersion,
            cpuPct = clampPct(o.metrics.cpuPct),
            memPct = clampPct(o.metrics.memPct),
            uptimeSec = o.metrics.uptimeSec,
            datastoreFreeBytes = o.metrics.datastoreFreeBytes,
            datastoreTotalBytes = o.metrics.datastoreTotalBytes,
            vmsRunning = o.metrics.vmsRunning,
            vmsTotal = o.metrics.vmsTotal,
            lastSuccessAt = h.lastSuccessAt,
            failCount = o.poll?.failCount ?: 0,
            backoffUntil = o.poll?.backoffUntil?.takeIf { it > 0 },
            enabled = h.enabled != 0,
            accentColor = h.accentColor,
            connected = connected,
            connecting = connecting,
        )
    }

    fun toDashboardUi(
        data: HostDashboardData,
        hostId: String,
        connected: Boolean,
        pollingActive: Boolean,
        summary: DbSummary?,
        vmQuery: String = "",
        vmFilter: VmFilter = VmFilter.ALL,
        refreshing: Boolean = false,
        connecting: Boolean = false,
    ): DashboardUi {
        val h = data.host
        if (h == null) {
            return DashboardUi(
                hostId = hostId,
                found = false,
                connected = connected,
                pollingActive = pollingActive,
                summary = summary,
                vmQuery = vmQuery,
                vmFilter = vmFilter,
                refreshing = refreshing,
            )
        }
        return DashboardUi(
            hostId = hostId,
            found = true,
            title = hostTitle(h.alias, h.url),
            url = h.url,
            productVersion = h.productVersion,
            build = h.build,
            apiVersion = h.apiVersion,
            role = h.role,
            status = statusOf(
                enabled = h.enabled != 0,
                errorCode = h.lastErrorCode,
                stale = data.stale,
                hasSuccess = h.lastSuccessAt != null,
                connected = connected,
            ),
            errorCode = h.lastErrorCode,
            failCount = data.poll?.failCount ?: 0,
            backoffUntil = data.poll?.backoffUntil?.takeIf { it > 0 },
            lastSuccessAt = h.lastSuccessAt,
            stale = data.stale,
            connected = connected,
            pollingActive = pollingActive,
            metrics = data.metrics.copy(
                cpuPct = clampPct(data.metrics.cpuPct),
                memPct = clampPct(data.metrics.memPct),
                diskPct = clampPct(data.metrics.diskPct),
            ),
            vms = data.vms.map {
                VmRowUi(
                    morId = it.morId,
                    name = it.name,
                    powerState = it.powerState,
                    numCpu = it.numCpu,
                    memoryMB = it.memoryMB,
                    guestFullName = it.guestFullName,
                    toolsStatus = it.toolsStatus,
                    guestIp = it.guestIp,
                    snapshotCount = it.snapshotCount,
                )
            },
            datastores = data.datastores.map {
                DatastoreRowUi(
                    name = it.name,
                    type = it.type,
                    capacityBytes = it.capacityBytes,
                    freeBytes = it.freeBytes,
                    accessible = it.accessible,
                )
            },
            cpuSeries = data.cpuSeries,
            memSeries = data.memSeries,
            netSeries = data.netSeries,
            diskSeries = data.diskSeries,
            summary = summary,
            vmQuery = vmQuery,
            vmFilter = vmFilter,
            refreshing = refreshing,
            vendor = h.vendor,
            model = h.model,
            cpuModel = h.cpuModel,
            cpuMhz = h.cpuMhz,
            numCpuCores = h.numCpuCores,
            numCpuThreads = h.numCpuThreads,
            numNics = h.numNics,
            inMaintenanceMode = h.inMaintenanceMode?.let { it != 0 },
            memorySizeBytes = h.memorySizeBytes,
            license = data.license,
            networks = data.networks,
            netRxSeries = data.netRxSeries,
            netTxSeries = data.netTxSeries,
            accentColor = h.accentColor,
            hasNetworkData = data.networks.pnics.isNotEmpty() ||
                data.networks.vnics.isNotEmpty() ||
                data.networks.vswitches.isNotEmpty(),
            connecting = connecting,
        )
    }

    /** Текущее значение серии для спарклайна (последняя точка). */
    fun lastValue(points: List<SamplePoint>): Double? = points.lastOrNull()?.value
}
