package app.vpod.console.core

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

// DTO строго по схемам Б.3 (имена полей совпадают с JSON Go-ядра).
// Отсутствующее значение — null (правила типов Б.3).

@Serializable
data class CoreVersionInfo(
    val core: String = "",
    val govmomi: String = "",
    val go: String = "",
)

@Serializable
data class TlsProbeInfo(
    val sha256: String = "",
    val subject: String = "",
    val issuer: String = "",
    val notAfter: String = "",
    val protocol: String = "",
    val cipher: String = "",
)

@Serializable
data class PermissionDto(
    val principal: String = "",
    val group: Boolean = false,
    val roleId: Int = 0,
    val roleName: String = "",
    val propagate: Boolean = false,
)

@Serializable
data class ConnectResultDto(
    val hostApiVersion: String = "",
    val productVersion: String = "",
    val build: String = "",
    val role: String = "",
    val permissions: List<PermissionDto> = emptyList(),
)

@Serializable
data class SessionStatusDto(
    val connected: Boolean = false,
    val apiVersion: String = "",
    val lastError: String = "",
)

@Serializable
data class HostAboutDto(
    val name: String = "",
    val version: String = "",
    val build: String = "",
    val apiVersion: String = "",
    val productLineId: String = "",
    val osType: String = "",
    // MoRef хоста (например "ha-host") — нужен таблице entity.
    val morId: String = "",
)

@Serializable
data class HardwareDto(
    val vendor: String = "",
    val model: String = "",
    val uuid: String = "",
    val cpuModel: String = "",
    val cpuMhz: Double? = null,
    val numCpuPkgs: Int = 0,
    val numCpuCores: Int = 0,
    val numCpuThreads: Int = 0,
    val numNics: Int = 0,
    val numHbas: Int = 0,
    val memorySizeBytes: Long? = null,
)

@Serializable
data class QuickStatsDto(
    val overallCpuUsageMhz: Double? = null,
    val overallMemoryUsageMb: Double? = null,
    val uptimeSec: Long? = null,
)

@Serializable
data class RuntimeDto(
    val connectionState: String = "",
    val powerState: String = "",
    val inMaintenanceMode: Boolean = false,
    val bootTimeMs: Long? = null,
)

@Serializable
data class HostSummaryDto(
    val hardware: HardwareDto = HardwareDto(),
    val quickStats: QuickStatsDto = QuickStatsDto(),
    val runtime: RuntimeDto = RuntimeDto(),
    val uptimeSec: Long? = null,
)

@Serializable
data class VMConfigDto(
    val guestFullName: String = "",
    val numCpu: Int = 0,
    val memoryMB: Long = 0,
    val version: String = "",
    val uuid: String = "",
    val firmware: String = "",
)

@Serializable
data class VmDto(
    val morId: String = "",
    val name: String = "",
    val powerState: String = "",
    val connectionState: String = "",
    val numCpu: Int? = null,
    val memoryMB: Long? = null,
    val guestFullName: String = "",
    val toolsStatus: String = "",
    val guestIp: String? = null,
    val hostMor: String? = null,
    val snapshotCount: Int? = null,
    val cpuUsageMhz: Double? = null,
    val memoryUsageMb: Double? = null,
    val config: VMConfigDto? = null,
)

@Serializable
data class VmsResultDto(
    val vms: List<VmDto> = emptyList(),
)

@Serializable
data class DatastoreDto(
    val morId: String = "",
    val name: String = "",
    val type: String = "",
    val capacityBytes: Long = 0,
    val freeBytes: Long = 0,
    val accessible: Boolean = false,
    val url: String = "",
)

@Serializable
data class DatastoresResultDto(
    val datastores: List<DatastoreDto> = emptyList(),
)

@Serializable
data class PnicDto(
    val device: String = "",
    val mac: String = "",
    val driver: String = "",
    val pci: String = "",
    val linkSpeedMb: Int? = null,
    val duplex: String = "",
    val wakeOnLanSupported: Boolean = false,
)

@Serializable
data class VnicDto(
    val device: String = "",
    val portgroup: String = "",
    val mac: String = "",
    val mtu: Int = 0,
    val dhcp: Boolean = false,
    val ipAddress: List<String> = emptyList(),
    val subnetMask: List<String> = emptyList(),
)

@Serializable
data class VswitchDto(
    val name: String = "",
    val numPorts: Int = 0,
    val numPortsAvailable: Int = 0,
    val mtu: Int = 0,
    val uplinks: List<String> = emptyList(),
    val portgroups: List<String> = emptyList(),
)

@Serializable
data class NetworkResultDto(
    val pnic: List<PnicDto> = emptyList(),
    val vnic: List<VnicDto> = emptyList(),
    val vswitch: List<VswitchDto> = emptyList(),
)

@Serializable
data class CounterDefDto(
    val key: Int = 0,
    val name: String = "",
    val group: String = "",
    val unit: String = "",
    val rollup: String = "",
    val statsType: String = "",
)

@Serializable
data class CountersResultDto(
    val counters: List<CounterDefDto> = emptyList(),
)

@Serializable
data class AvailableResultDto(
    val counters: List<String> = emptyList(),
)

@Serializable
data class SeriesDto(
    val counter: String = "",
    val instance: String = "",
    val unit: String = "",
    val points: List<List<JsonElement?>> = emptyList(),
)

@Serializable
data class MissingDto(
    val counter: String = "",
    val reason: String = "",
)

@Serializable
data class PerfQueryResultDto(
    val series: List<SeriesDto> = emptyList(),
    val missing: List<MissingDto> = emptyList(),
)

@Serializable
data class EventDto(
    val key: Long = 0,
    val tsMs: Long = 0,
    val type: String = "",
    val severity: String = "",
    val message: String = "",
    val vmMor: String? = null,
    val userName: String = "",
)

@Serializable
data class EventsResultDto(
    val events: List<EventDto> = emptyList(),
)

@Serializable
data class SensorDto(
    val id: String = "",
    val name: String = "",
    val sensorType: String = "",
    val value: Double? = null,
    val unit: String = "",
    val status: String = "",
)

@Serializable
data class SensorsResultDto(
    val sensors: List<SensorDto> = emptyList(),
)

@Serializable
data class TaskDto(
    val key: String = "",
    val tsMs: Long = 0,
    val description: String = "",
    val state: String = "",
    val progress: Int = 0,
    val errorMsg: String = "",
    val entityName: String = "",
)

@Serializable
data class TasksResultDto(
    val tasks: List<TaskDto> = emptyList(),
)

@Serializable
data class LicenseFeatureDto(
    val key: String = "",
    val label: String = "",
)

@Serializable
data class LicenseInfoDto(
    val edition: String = "",
    val name: String = "",
    val isFree: Boolean? = null,
    val expiresAt: Long? = null,
    val keys: List<String> = emptyList(),
    // Этап 15: свойства лицензии для окна «подробнее» (из LicenseManager.Properties).
    val productName: String = "",
    val productVersion: String = "",
    val countDisabled: String = "",
    val features: List<LicenseFeatureDto> = emptyList(),
    val total: String = "",
    val used: String = "",
    val costUnit: String = "",
    val fileVersion: String = "",
    val source: String = "",
)

@Serializable
data class SshCapsDto(
    val enabled: Boolean = false,
    val reachable: Boolean = false,
)

@Serializable
data class CapsDto(
    val apiVersion: String = "",
    val isFree: Boolean? = null,
    val role: String = "",
    val canWrite: Boolean = false,
    val ssh: SshCapsDto = SshCapsDto(),
)

@Serializable
data class SshStatusDto(
    val enabled: Boolean = false,
    val reachable: Boolean = false,
    val hostKeySha256: String? = null,
    val shellTimeoutSec: Long? = null,
)

@Serializable
data class SshExecResultDto(
    val stdout: String = "",
    val stderr: String = "",
    val exitCode: Int = 0,
    val durationMs: Long = 0,
)

@Serializable
data class SshLogsResultDto(
    val lines: List<String> = emptyList(),
)

@Serializable
data class LogLineDto(
    val seq: Long = 0,
    val tsMs: Long = 0,
    val level: String = "",
    val message: String = "",
)

@Serializable
data class LogsDrainResultDto(
    val lines: List<LogLineDto> = emptyList(),
    val nextSeq: Long = 0,
)

// --- Запросы (args) ---

@Serializable
data class TlsModeDto(
    val mode: String,
    val pinSha256: String? = null,
)

@Serializable
data class ProbeArgs(
    val url: String,
    val legacy: Boolean = false,
)

@Serializable
data class ConnectArgs(
    val hostId: String,
    val url: String,
    val user: String,
    val password: String,
    val tls: TlsModeDto,
    val locale: String? = null,
)

@Serializable
data class VmsArgs(
    val hostId: String,
    val includeConfig: Boolean = false,
)

@Serializable
data class PerfQueryArgs(
    val hostId: String,
    val entityType: String,
    val entityId: String,
    val counters: List<String>,
    val startMs: Long,
    val endMs: Long,
    val intervalSec: Int,
)

@Serializable
data class HostArgs(val hostId: String)

/** Сводка «Собрать»: всё, что показано пользователю, в одном объекте. */
@Serializable
data class CollectedDto(
    val collectedAtMs: Long,
    val host: JsonObject,
    val vms: JsonObject,
    val datastores: JsonObject,
    val perf: JsonObject,
    val warnings: Map<String, List<String>> = emptyMap(),
)
