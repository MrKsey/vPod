package app.vpod.console.core

import kotlinx.serialization.Serializable

// DTO управляющих операций этапов 9–14 (имена полей совпадают с JSON Go-ядра).
// Все поля с дефолтами: отсутствие ключа в JSON не ломает разбор.
// SshStatusDto уже объявлен в Dto.kt (те же поля) и переиспользуется.

@Serializable
data class TaskResultDto(
    val taskKey: String = "",
    val state: String = "",
    val progress: Int = 0,
    val errorMsg: String = "",
    val durationMs: Long = 0,
)

@Serializable
data class SnapshotNodeDto(
    val id: String = "",
    val name: String = "",
    val description: String = "",
    val createTimeMs: Long = 0,
    val state: String = "",
    val quiesced: Boolean = false,
    val children: List<SnapshotNodeDto> = emptyList(),
)

@Serializable
data class SnapshotListDto(
    val snapshots: List<SnapshotNodeDto> = emptyList(),
    val currentId: String = "",
)

@Serializable
data class VmDeviceDto(
    val key: Int = 0,
    val kind: String = "",
    val label: String = "",
    val summary: String = "",
)

@Serializable
data class VmManageConfigDto(
    val numCpus: Int = 0,
    val memoryMB: Long = 0,
    val cpuHotAddEnabled: Boolean = false,
    val memoryHotAddEnabled: Boolean = false,
    val guestFullName: String = "",
    val powerState: String = "",
    val extraConfig: Map<String, String> = emptyMap(),
    val devices: List<VmDeviceDto> = emptyList(),
    val datastoreName: String = "",
    val datastoreFreeBytes: Long = 0,
    val datastoreCapacityBytes: Long = 0,
)

@Serializable
data class VmScreenshotDto(
    val mimeType: String = "",
    val dataBase64: String = "",
    val width: Int = 0,
    val height: Int = 0,
    val sizeBytes: Int = 0,
)

@Serializable
data class VmLogsDto(
    val file: String = "",
    val lines: List<String> = emptyList(),
    val totalBytes: Long = 0,
    val truncated: Boolean = false,
)

@Serializable
data class HostServiceSetDto(
    val id: String = "",
    val running: Boolean = false,
)

@Serializable
data class HostServiceDto(
    val id: String = "",
    val label: String = "",
    val running: Boolean = false,
    val policy: String = "",
    val required: Boolean = false,
)

@Serializable
data class HostServiceListDto(
    val services: List<HostServiceDto> = emptyList(),
)

@Serializable
data class HostNtpDto(
    val enabled: Boolean? = null,
    val ntpdRunning: Boolean? = null,
    val servers: List<String> = emptyList(),
    val timeZone: String = "",
    val systemClockProtocol: String = "",
)

@Serializable
data class HostSnmpTargetDto(
    val hostName: String = "",
    val port: Int = 162,
)

@Serializable
data class HostSnmpDto(
    val enabled: Boolean = false,
    val port: Int = 161,
    val readOnlyCommunities: List<String> = emptyList(),
    val trapTargets: List<HostSnmpTargetDto> = emptyList(),
)

@Serializable
data class SshExecDto(
    val stdout: String = "",
    val stderr: String = "",
    val exitCode: Int = 0,
    val durationMs: Long = 0,
    val mutating: Boolean = false,
)

@Serializable
data class SshLogsDto(
    val lines: List<String> = emptyList(),
)
