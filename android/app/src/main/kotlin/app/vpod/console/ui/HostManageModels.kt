package app.vpod.console.ui

import app.vpod.console.core.AppError

/**
 * Этап 14 (Приложения В и Д ТЗ): модели экрана управления хостом и SSH-каналом.
 * Только данные для UI; все вызовы ядра выполняются через [HostManageActions].
 */
data class HostServiceUi(
    val id: String,
    val label: String,
    val running: Boolean,
)

data class SshCommandUi(
    val name: String,
    val title: String,
    val mutating: Boolean,
    val params: List<SshParamUi> = emptyList(),
)

data class SshParamUi(
    val key: String,
    val label: String,
    val kind: SshParamKind,
    val value: String = "",
)

enum class SshParamKind { TEXT, BOOL, INT, PASSWORD }

data class SshResultUi(
    val command: String,
    val stdout: String,
    val stderr: String,
    val exitCode: Int,
    val durationMs: Long,
    val mutating: Boolean,
)

data class SshUi(
    val enabled: Boolean = false,
    val reachable: Boolean = false,
    val hostKeySha256: String? = null,
    val shellTimeoutSec: Long? = null,
    val busy: Boolean = false,
    val result: SshResultUi? = null,
    val error: String? = null,
)

/** Текущая конфигурация NTP хоста (host.datetime.get). */
data class NtpUi(
    val loaded: Boolean = false,
    val enabled: Boolean? = null,
    val ntpdRunning: Boolean? = null,
    val servers: List<String> = emptyList(),
    val timeZone: String = "",
)

/** Текущая конфигурация SNMP хоста (host.snmp.get). */
data class SnmpUi(
    val loaded: Boolean = false,
    val enabled: Boolean = false,
    val port: Int = 161,
    val trapTargets: List<String> = emptyList(),
)

data class HostManageUi(
    val hostId: String = "",
    val found: Boolean = false,
    val loading: Boolean = false,
    val refreshing: Boolean = false,
    val title: String = "",
    val inMaintenanceMode: Boolean? = null,
    val services: List<HostServiceUi> = emptyList(),
    val servicesLoaded: Boolean = false,
    val ntp: NtpUi = NtpUi(),
    val snmp: SnmpUi = SnmpUi(),
    val task: TaskUi? = null,
    val busyAction: String? = null,
    val ssh: SshUi = SshUi(),
    val logs: List<String> = emptyList(),
    val logsFile: String = "",
    val logsLoading: Boolean = false,
    val logsError: String? = null,
    val message: String? = null,
    val error: AppError? = null,
)

// TaskUi объявлен в VmManageModels.kt (общий тип этапов 10–14) и переиспользуется здесь.

data class HostManageActions(
    val refresh: () -> Unit,
    val enterMaintenance: () -> Unit,
    val exitMaintenance: () -> Unit,
    val rebootHost: (reason: String) -> Unit,
    val shutdownHost: () -> Unit,
    val setService: (id: String, enabled: Boolean) -> Unit,
    val loadServices: () -> Unit,
    val addVSwitch: (name: String) -> Unit,
    val addPortgroup: (name: String, vswitch: String, vlanId: Int) -> Unit,
    val setDns: (hostName: String, domainName: String, servers: List<String>) -> Unit,
    val setNtp: (enabled: Boolean, servers: List<String>) -> Unit,
    val addAccount: (id: String, password: String, description: String) -> Unit,
    val storageRescan: () -> Unit,
    val setSnmp: (enabled: Boolean, target: String) -> Unit,
    val sshStatus: () -> Unit,
    val sshExec: (command: String, params: Map<String, String>) -> Unit,
    val loadLogs: (file: String, lines: Int) -> Unit,
    val clearMessage: () -> Unit,
)
