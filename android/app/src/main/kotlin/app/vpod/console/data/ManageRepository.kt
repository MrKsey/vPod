package app.vpod.console.data

import android.content.Context
import app.vpod.console.BuildConfig
import app.vpod.console.core.AppError
import app.vpod.console.core.CapsDto
import app.vpod.console.core.CoreCallResult
import app.vpod.console.core.CoreClient
import app.vpod.console.core.CoreEnvelope
import app.vpod.console.core.ErrorCode
import app.vpod.console.core.HostNtpDto
import app.vpod.console.core.HostServiceListDto
import app.vpod.console.core.HostServiceSetDto
import app.vpod.console.core.HostSnmpDto
import app.vpod.console.core.LicenseInfoDto
import app.vpod.console.core.SnapshotListDto
import app.vpod.console.core.SshExecDto
import app.vpod.console.core.SshLogsDto
import app.vpod.console.core.SshStatusDto
import app.vpod.console.core.TaskResultDto
import app.vpod.console.core.VmManageConfigDto
import app.vpod.console.core.VmLogsDto
import app.vpod.console.core.VmScreenshotDto
import app.vpod.console.core.VpodCoreClient
import app.vpod.console.data.db.AppDatabase
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

/**
 * Слой данных управляющих операций этапов 9–14 (Go-ядро уже реализовано).
 *
 * Правила:
 * - read-only режим блокирует все управляющие вызовы до обращения к ядру;
 * - feature-флаг MANAGE_ENABLED блокирует управление целиком;
 * - явные признаки free-лицензии / canWrite=false из host_capabilities блокируют вызов;
 * - разрушающие операции требуют confirm=true (без аудита при отказе);
 * - каждый фактический вызов ядра пишется в audit_log (пароли маскируются);
 * - задачи, вернувшие state="running", ожидаются через vm.taskStatus (waitTask).
 */
class ManageRepository(
    private val core: CoreClient,
    private val db: AppDatabase,
    private val monitor: MonitorRepository,
    private val settings: SettingsStore,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    companion object {
        /** Методы, разрешённые в режиме «только чтение». */
        private val READ_ONLY_METHODS = setOf(
            "snapshot.list",
            "vm.config.get",
            "vm.screenshot",
            "vm.logs",
            "ssh.status",
            "ssh.logs",
            "host.logs.tail",
            "host.service.list",
            "host.datetime.get",
            "host.snmp.get",
        )

        private const val OUTPUT_TAIL_CHARS = 200

        fun create(context: Context): ManageRepository {
            val app = context.applicationContext
            return ManageRepository(
                core = VpodCoreClient,
                db = AppDatabase.get(app),
                monitor = MonitorRepository.create(app),
                settings = SettingsStore(app),
            )
        }
    }

    // ------------------------------------------------------------- guards

    private fun isReadOnlyMethod(method: String): Boolean = method in READ_ONLY_METHODS

    private suspend fun checkGuards(hostId: String, method: String) {
        if (!BuildConfig.MANAGE_ENABLED) {
            throw AppError.Coded(
                ErrorCode.NOT_IMPLEMENTED,
                "Management operations are disabled by feature flag",
                "",
                false,
                null,
            )
        }
        if (isReadOnlyMethod(method)) return
        if (settings.load().readOnly) {
            throw AppError.Coded(
                ErrorCode.NO_PERMISSION,
                "Read-only mode is enabled",
                "Turn off Read-only in Settings to perform management operations",
                false,
                null,
            )
        }
        checkCapabilities(hostId)
    }

    /**
     * Проверка возможностей хоста по сохранённым caps.detect + license.info
     * (host_capabilities) и флагам hosts. Блокируем только при явных признаках.
     */
    private suspend fun checkCapabilities(hostId: String) {
        var isFree: Boolean? = null
        var canWrite: Boolean? = null

        val capEntity = runCatching { db.capabilityDao().get(hostId) }.getOrNull()
        if (capEntity != null) {
            val root = runCatching {
                CoreEnvelope.json.parseToJsonElement(capEntity.json).jsonObject
            }.getOrNull()
            val capsObj = root?.get("caps") as? JsonObject
            if (capsObj != null) {
                val caps = runCatching {
                    CoreEnvelope.json.decodeFromJsonElement(CapsDto.serializer(), capsObj)
                }.getOrNull()
                if (caps != null) {
                    if (caps.isFree != null) isFree = caps.isFree
                    if (capsObj.containsKey("canWrite")) canWrite = caps.canWrite
                }
            }
            val licenseObj = root?.get("license") as? JsonObject
            if (licenseObj != null) {
                val lic = runCatching {
                    CoreEnvelope.json.decodeFromJsonElement(LicenseInfoDto.serializer(), licenseObj)
                }.getOrNull()
                if (lic?.isFree == true) isFree = true
            }
        }
        if (isFree == null || canWrite == null) {
            val host = runCatching { db.hostDao().get(hostId) }.getOrNull()
            if (host != null) {
                if (isFree == null && host.isFree != null) isFree = host.isFree == 1
                if (canWrite == null && host.canWriteApi != null) canWrite = host.canWriteApi != 0
            }
        }

        if (isFree == true) {
            throw AppError.Coded(
                ErrorCode.LICENSE_RESTRICTED,
                "Host license does not allow management operations",
                "Use a licensed host to perform management operations",
                false,
                null,
            )
        }
        if (canWrite == false) {
            throw AppError.Coded(
                ErrorCode.NO_PERMISSION,
                "The current user cannot modify this host",
                "Sign in with an account that has write permissions",
                false,
                null,
            )
        }
    }

    private fun requireConfirm(confirm: Boolean) {
        if (!confirm) {
            throw AppError.Coded(
                ErrorCode.TASK_FAILED,
                "Confirmation required",
                "confirm the operation in the UI",
                false,
                null,
            )
        }
    }

    // ------------------------------------------------------------- call

    /**
     * Единая точка вызова ядра: guard'ы, аудит (успех/ошибка), замер длительности.
     * channel: "wsapi" (по умолчанию) или "ssh" для sshExec/sshLogs/hostLogsTail.
     */
    private suspend fun call(
        hostId: String,
        method: String,
        args: JsonObject,
        timeoutSec: Int = 60,
        channel: String = "wsapi",
    ): JsonElement {
        checkGuards(hostId, method)
        val paramsRedacted = ManageMath.redactParams(method, paramsOf(args))
        val t0 = System.nanoTime()
        try {
            val res: CoreCallResult = core.call(method, args, hostId, timeoutSec, opId = null)
            val durationMs = (System.nanoTime() - t0) / 1_000_000
            var exitCode: Int? = null
            var outputTail: String? = null
            if (channel == "ssh" && method == "ssh.exec") {
                val dto = runCatching {
                    decode(res.data, SshExecDto.serializer())
                }.getOrNull()
                if (dto != null) {
                    exitCode = dto.exitCode
                    outputTail = tailOf(dto.stdout, dto.stderr)
                }
            }
            monitor.appendAudit(
                hostId = hostId,
                channel = channel,
                method = method,
                paramsRedacted = paramsRedacted,
                resultCode = "OK",
                durationMs = durationMs,
                exitCode = exitCode,
                outputTail = outputTail,
            )
            return res.data
        } catch (e: CancellationException) {
            throw e
        } catch (e: AppError) {
            val durationMs = (System.nanoTime() - t0) / 1_000_000
            monitor.appendAudit(
                hostId = hostId,
                channel = channel,
                method = method,
                paramsRedacted = paramsRedacted,
                resultCode = e.code.wire,
                durationMs = durationMs,
            )
            throw e
        } catch (e: Exception) {
            val durationMs = (System.nanoTime() - t0) / 1_000_000
            monitor.appendAudit(
                hostId = hostId,
                channel = channel,
                method = method,
                paramsRedacted = paramsRedacted,
                resultCode = ErrorCode.INTERNAL.wire,
                durationMs = durationMs,
            )
            throw AppError.Internal(e.message ?: "internal error")
        }
    }

    private fun paramsOf(args: JsonObject): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        for ((k, v) in args) {
            if (v is JsonObject) {
                for ((k2, v2) in v) out["$k.$k2"] = primitiveText(v2)
            } else {
                out[k] = primitiveText(v)
            }
        }
        return out
    }

    private fun primitiveText(v: JsonElement): String = when {
        v is JsonNull -> "null"
        v is JsonPrimitive && v.isString -> v.content
        else -> v.toString()
    }

    private fun tailOf(vararg parts: String): String {
        val combined = parts.filter { it.isNotEmpty() }.joinToString("\n")
        return if (combined.length > OUTPUT_TAIL_CHARS) combined.takeLast(OUTPUT_TAIL_CHARS) else combined
    }

    private fun <T> decode(data: JsonElement, serializer: KSerializer<T>): T =
        CoreEnvelope.json.decodeFromJsonElement(serializer, data)

    // ------------------------------------------------------------- tasks

    /**
     * Ожидание задачи: опрос vm.taskStatus, пока state=="running" и не истёк таймаут.
     * По таймауту возвращает последний результат со state="running".
     */
    suspend fun waitTask(
        hostId: String,
        taskKey: String,
        timeoutMs: Long = 180_000,
        pollMs: Long = 700,
    ): TaskResultDto {
        if (taskKey.isBlank()) return TaskResultDto()
        val start = clock()
        val deadline = start + timeoutMs
        var last = TaskResultDto(taskKey = taskKey, state = "running")
        while (true) {
            delay(pollMs)
            val args = buildJsonObject {
                put("hostId", hostId)
                put("taskKey", taskKey)
            }
            val data = call(hostId, "vm.taskStatus", args)
            val dto = decode(data, TaskResultDto.serializer())
            last = dto
            if (dto.state != "running") return dto
            if (clock() >= deadline) {
                val elapsed = clock() - start
                return dto.copy(
                    state = "running",
                    durationMs = maxOf(dto.durationMs, elapsed),
                )
            }
        }
    }

    /** Вызов, возвращающий задачу; если она ещё running — дожидается завершения. */
    private suspend fun taskCall(
        hostId: String,
        method: String,
        args: JsonObject,
        timeoutSec: Int = 60,
    ): TaskResultDto {
        val started = clock()
        val data = call(hostId, method, args, timeoutSec)
        val dto = decode(data, TaskResultDto.serializer())
        if (dto.state == "running" && dto.taskKey.isNotEmpty()) {
            val waited = waitTask(hostId, dto.taskKey)
            val total = clock() - started
            return waited.copy(durationMs = if (total > 0) total else waited.durationMs)
        }
        return dto
    }

    // ------------------------------------------------------------- VM power

    suspend fun powerOn(hostId: String, morId: String): TaskResultDto =
        taskCall(
            hostId,
            "vm.powerOn",
            buildJsonObject {
                put("hostId", hostId)
                put("morId", morId)
            },
        )

    suspend fun powerOff(hostId: String, morId: String, confirm: Boolean): TaskResultDto {
        requireConfirm(confirm)
        return taskCall(
            hostId,
            "vm.powerOff",
            buildJsonObject {
                put("hostId", hostId)
                put("morId", morId)
                put("confirm", confirm)
            },
        )
    }

    suspend fun `suspend`(hostId: String, morId: String): TaskResultDto =
        taskCall(
            hostId,
            "vm.suspend",
            buildJsonObject {
                put("hostId", hostId)
                put("morId", morId)
            },
        )

    /** Псевдоним для [suspend] (ключевое слово Kotlin). */
    suspend fun suspendVm(hostId: String, morId: String): TaskResultDto = `suspend`(hostId, morId)

    suspend fun reset(hostId: String, morId: String, confirm: Boolean): TaskResultDto {
        requireConfirm(confirm)
        return taskCall(
            hostId,
            "vm.reset",
            buildJsonObject {
                put("hostId", hostId)
                put("morId", morId)
                put("confirm", confirm)
            },
        )
    }

    suspend fun shutdownGuest(hostId: String, morId: String, confirm: Boolean): TaskResultDto {
        requireConfirm(confirm)
        return taskCall(
            hostId,
            "vm.shutdownGuest",
            buildJsonObject {
                put("hostId", hostId)
                put("morId", morId)
                put("confirm", confirm)
            },
        )
    }

    suspend fun rebootGuest(hostId: String, morId: String, confirm: Boolean): TaskResultDto {
        requireConfirm(confirm)
        return taskCall(
            hostId,
            "vm.rebootGuest",
            buildJsonObject {
                put("hostId", hostId)
                put("morId", morId)
                put("confirm", confirm)
            },
        )
    }

    suspend fun taskStatus(hostId: String, taskKey: String): TaskResultDto {
        val data = call(
            hostId,
            "vm.taskStatus",
            buildJsonObject {
                put("hostId", hostId)
                put("taskKey", taskKey)
            },
        )
        return decode(data, TaskResultDto.serializer())
    }

    // ------------------------------------------------------------- snapshots

    suspend fun snapshotList(hostId: String, morId: String): SnapshotListDto {
        val data = call(
            hostId,
            "snapshot.list",
            buildJsonObject {
                put("hostId", hostId)
                put("morId", morId)
            },
        )
        return decode(data, SnapshotListDto.serializer())
    }

    suspend fun snapshotCreate(
        hostId: String,
        morId: String,
        name: String,
        description: String,
        memory: Boolean,
        quiesce: Boolean,
        confirm: Boolean,
    ): TaskResultDto {
        requireConfirm(confirm)
        return taskCall(
            hostId,
            "snapshot.create",
            buildJsonObject {
                put("hostId", hostId)
                put("morId", morId)
                put("name", name)
                put("description", description)
                put("memory", memory)
                put("quiesce", quiesce)
                put("confirm", confirm)
            },
        )
    }

    suspend fun snapshotRevert(
        hostId: String,
        morId: String,
        snapshotId: String,
        confirm: Boolean,
    ): TaskResultDto {
        requireConfirm(confirm)
        return taskCall(
            hostId,
            "snapshot.revert",
            buildJsonObject {
                put("hostId", hostId)
                put("morId", morId)
                put("snapshotId", snapshotId)
                put("confirm", confirm)
            },
        )
    }

    suspend fun snapshotRemove(
        hostId: String,
        morId: String,
        snapshotId: String,
        removeChildren: Boolean,
        confirm: Boolean,
    ): TaskResultDto {
        requireConfirm(confirm)
        return taskCall(
            hostId,
            "snapshot.remove",
            buildJsonObject {
                put("hostId", hostId)
                put("morId", morId)
                put("snapshotId", snapshotId)
                put("removeChildren", removeChildren)
                put("confirm", confirm)
            },
        )
    }

    suspend fun snapshotRemoveAll(hostId: String, morId: String, confirm: Boolean): TaskResultDto {
        requireConfirm(confirm)
        return taskCall(
            hostId,
            "snapshot.removeAll",
            buildJsonObject {
                put("hostId", hostId)
                put("morId", morId)
                put("confirm", confirm)
            },
        )
    }

    // ------------------------------------------------------------- VM config

    suspend fun configGet(hostId: String, morId: String): VmManageConfigDto {
        val data = call(
            hostId,
            "vm.config.get",
            buildJsonObject {
                put("hostId", hostId)
                put("morId", morId)
            },
        )
        return decode(data, VmManageConfigDto.serializer())
    }

    suspend fun configSet(
        hostId: String,
        morId: String,
        numCpus: Int?,
        memoryMB: Long?,
        extraConfig: Map<String, String>,
        extraConfigRemove: List<String>,
        confirm: Boolean,
    ): TaskResultDto {
        requireConfirm(confirm)
        val args = buildJsonObject {
            put("hostId", hostId)
            put("morId", morId)
            if (numCpus != null) put("numCpus", numCpus)
            if (memoryMB != null) put("memoryMB", memoryMB)
            put(
                "extraConfig",
                buildJsonObject {
                    for ((k, v) in extraConfig) put(k, v)
                },
            )
            put(
                "extraConfigRemove",
                buildJsonArray {
                    for (key in extraConfigRemove) add(JsonPrimitive(key))
                },
            )
            put("confirm", confirm)
        }
        return taskCall(hostId, "vm.config.set", args)
    }

    suspend fun diskAdd(
        hostId: String,
        morId: String,
        capacityGB: Long,
        thin: Boolean,
        datastore: String,
        confirm: Boolean,
    ): TaskResultDto {
        requireConfirm(confirm)
        return taskCall(
            hostId,
            "vm.disk.add",
            buildJsonObject {
                put("hostId", hostId)
                put("morId", morId)
                put("capacityGB", capacityGB)
                put("thin", thin)
                put("datastore", datastore)
                put("confirm", confirm)
            },
        )
    }

    suspend fun deviceRemove(
        hostId: String,
        morId: String,
        deviceKey: Int,
        confirm: Boolean,
    ): TaskResultDto {
        requireConfirm(confirm)
        return taskCall(
            hostId,
            "vm.device.remove",
            buildJsonObject {
                put("hostId", hostId)
                put("morId", morId)
                put("deviceKey", deviceKey)
                put("confirm", confirm)
            },
        )
    }

    // ------------------------------------------------------------- VM screen/logs

    suspend fun screenshot(hostId: String, morId: String): VmScreenshotDto {
        val data = call(
            hostId,
            "vm.screenshot",
            buildJsonObject {
                put("hostId", hostId)
                put("morId", morId)
            },
        )
        return decode(data, VmScreenshotDto.serializer())
    }

    suspend fun vmLogs(hostId: String, morId: String, lines: Int): VmLogsDto {
        val data = call(
            hostId,
            "vm.logs",
            buildJsonObject {
                put("hostId", hostId)
                put("morId", morId)
                put("lines", lines)
            },
        )
        return decode(data, VmLogsDto.serializer())
    }

    // ------------------------------------------------------------- host ops

    suspend fun hostReboot(hostId: String, confirm: Boolean, reason: String): TaskResultDto {
        requireConfirm(confirm)
        return taskCall(
            hostId,
            "host.op.reboot",
            buildJsonObject {
                put("hostId", hostId)
                put("confirm", confirm)
                put("reason", reason)
            },
        )
    }

    suspend fun hostShutdown(hostId: String, confirm: Boolean): TaskResultDto {
        requireConfirm(confirm)
        return taskCall(
            hostId,
            "host.op.shutdown",
            buildJsonObject {
                put("hostId", hostId)
                put("confirm", confirm)
            },
        )
    }

    suspend fun hostMaintenanceEnter(hostId: String, timeoutSec: Int): TaskResultDto =
        taskCall(
            hostId,
            "host.op.maintenanceEnter",
            buildJsonObject {
                put("hostId", hostId)
                put("timeoutSec", timeoutSec)
            },
        )

    suspend fun hostMaintenanceExit(hostId: String): TaskResultDto =
        taskCall(
            hostId,
            "host.op.maintenanceExit",
            buildJsonObject {
                put("hostId", hostId)
            },
        )

    /** Список служб хоста через SOAP (чтение, разрешено и в read-only). */
    suspend fun hostServiceList(hostId: String): HostServiceListDto {
        val data = call(
            hostId,
            "host.service.list",
            buildJsonObject {
                put("hostId", hostId)
            },
        )
        return decode(data, HostServiceListDto.serializer())
    }

    suspend fun hostServiceSet(hostId: String, id: String, enabled: Boolean): HostServiceSetDto {
        val data = call(
            hostId,
            "host.service.set",
            buildJsonObject {
                put("hostId", hostId)
                put("id", id)
                put("enabled", enabled)
            },
        )
        return decode(data, HostServiceSetDto.serializer())
    }

    /** Текущая конфигурация NTP хоста (чтение, разрешено и в read-only). */
    suspend fun hostDatetimeGet(hostId: String): HostNtpDto {
        val data = call(
            hostId,
            "host.datetime.get",
            buildJsonObject {
                put("hostId", hostId)
            },
        )
        return decode(data, HostNtpDto.serializer())
    }

    /** Текущая конфигурация SNMP хоста (чтение, разрешено и в read-only). */
    suspend fun hostSnmpGet(hostId: String): HostSnmpDto {
        val data = call(
            hostId,
            "host.snmp.get",
            buildJsonObject {
                put("hostId", hostId)
            },
        )
        return decode(data, HostSnmpDto.serializer())
    }

    suspend fun hostNetworkAddVSwitch(hostId: String, name: String): JsonElement =
        call(
            hostId,
            "host.network.addVSwitch",
            buildJsonObject {
                put("hostId", hostId)
                put("name", name)
            },
        )

    suspend fun hostNetworkAddPortgroup(
        hostId: String,
        name: String,
        vswitch: String,
        vlanId: Int,
    ): JsonElement = call(
        hostId,
        "host.network.addPortgroup",
        buildJsonObject {
            put("hostId", hostId)
            put("name", name)
            put("vswitch", vswitch)
            put("vlanId", vlanId)
        },
    )

    suspend fun hostNetworkSetDns(
        hostId: String,
        hostName: String,
        domainName: String,
        servers: List<String>,
    ): JsonElement = call(
        hostId,
        "host.network.setDns",
        buildJsonObject {
            put("hostId", hostId)
            put("hostName", hostName)
            put("domainName", domainName)
            put("servers", JsonArray(servers.map { JsonPrimitive(it) }))
        },
    )

    suspend fun hostDatetimeSetNtp(
        hostId: String,
        enabled: Boolean,
        servers: List<String>,
    ): JsonElement = call(
        hostId,
        "host.datetime.setNtp",
        buildJsonObject {
            put("hostId", hostId)
            put("enabled", enabled)
            put("servers", JsonArray(servers.map { JsonPrimitive(it) }))
        },
    )

    suspend fun hostAccountAdd(
        hostId: String,
        id: String,
        password: String,
        description: String,
    ): JsonElement = call(
        hostId,
        "host.account.add",
        buildJsonObject {
            put("hostId", hostId)
            put("id", id)
            put("password", password)
            put("description", description)
        },
    )

    suspend fun hostLockdownSet(hostId: String, mode: String): JsonElement =
        call(
            hostId,
            "host.lockdown.set",
            buildJsonObject {
                put("hostId", hostId)
                put("mode", mode)
            },
        )

    suspend fun hostOptionSet(hostId: String, name: String, value: String): JsonElement =
        call(
            hostId,
            "host.option.set",
            buildJsonObject {
                put("hostId", hostId)
                put("name", name)
                put("value", value)
            },
        )

    suspend fun hostStorageRescan(hostId: String): JsonElement =
        call(
            hostId,
            "host.storage.rescan",
            buildJsonObject {
                put("hostId", hostId)
            },
        )

    suspend fun hostSnmpSet(hostId: String, enabled: Boolean, target: String): JsonElement =
        call(
            hostId,
            "host.snmp.set",
            buildJsonObject {
                put("hostId", hostId)
                put("enabled", enabled)
                put("target", target)
            },
        )

    suspend fun hostPatchInstall(hostId: String): JsonElement =
        call(
            hostId,
            "host.patch.install",
            buildJsonObject {
                put("hostId", hostId)
            },
        )

    suspend fun hostLogsTail(hostId: String, file: String, lines: Int): SshLogsDto {
        val data = call(
            hostId,
            "host.logs.tail",
            buildJsonObject {
                put("hostId", hostId)
                put("file", file)
                put("lines", lines)
            },
            channel = "ssh",
        )
        return decode(data, SshLogsDto.serializer())
    }

    // ------------------------------------------------------------- SSH

    suspend fun sshStatus(hostId: String): SshStatusDto {
        val data = call(
            hostId,
            "ssh.status",
            buildJsonObject {
                put("hostId", hostId)
            },
        )
        return decode(data, SshStatusDto.serializer())
    }

    suspend fun sshExec(
        hostId: String,
        command: String,
        params: Map<String, JsonElement>,
    ): SshExecDto {
        val timeoutSec = if (command == "system.support.bundle") 600 else 60
        val data = call(
            hostId,
            "ssh.exec",
            buildJsonObject {
                put("hostId", hostId)
                put("command", command)
                put("params", JsonObject(params))
            },
            timeoutSec = timeoutSec,
            channel = "ssh",
        )
        return decode(data, SshExecDto.serializer())
    }

    suspend fun sshLogs(hostId: String, file: String, lines: Int): SshLogsDto {
        val data = call(
            hostId,
            "ssh.logs",
            buildJsonObject {
                put("hostId", hostId)
                put("file", file)
                put("lines", lines)
            },
            channel = "ssh",
        )
        return decode(data, SshLogsDto.serializer())
    }
}
