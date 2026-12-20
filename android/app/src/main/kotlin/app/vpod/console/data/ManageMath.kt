package app.vpod.console.data

import app.vpod.console.core.SnapshotNodeDto
import app.vpod.console.core.VmManageConfigDto
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Плоский узел дерева снапшотов (для LazyColumn). */
data class FlatSnapshot(
    val id: String,
    val name: String,
    val description: String,
    val createTimeMs: Long,
    val state: String,
    val quiesced: Boolean,
    val depth: Int,
)

/**
 * Чистые JVM-функции управляющих операций этапов 9–14 (без Android-зависимостей):
 * дерево снапшотов, валидация параметров, редакция секретов для audit_log.
 */
object ManageMath {

    private val IPV4 = Regex(
        """^(25[0-5]|2[0-4]\d|1\d\d|[1-9]?\d)(\.(25[0-5]|2[0-4]\d|1\d\d|[1-9]?\d)){3}$""",
    )

    private val IPV6 = Regex(
        """^(([0-9a-fA-F]{1,4}:){7}[0-9a-fA-F]{1,4}|([0-9a-fA-F]{1,4}:){1,7}:|([0-9a-fA-F]{1,4}:){1,6}:[0-9a-fA-F]{1,4}|([0-9a-fA-F]{1,4}:){1,5}(:[0-9a-fA-F]{1,4}){1,2}|([0-9a-fA-F]{1,4}:){1,4}(:[0-9a-fA-F]{1,4}){1,3}|([0-9a-fA-F]{1,4}:){1,3}(:[0-9a-fA-F]{1,4}){1,4}|([0-9a-fA-F]{1,4}:){1,2}(:[0-9a-fA-F]{1,4}){1,5}|[0-9a-fA-F]{1,4}:((:[0-9a-fA-F]{1,4}){1,6})|:((:[0-9a-fA-F]{1,4}){1,7}|:))$""",
    )

    private val HOSTNAME = Regex(
        """^(?=.{1,253}$)[A-Za-z0-9]([A-Za-z0-9-]{0,61}[A-Za-z0-9])?(\.[A-Za-z0-9]([A-Za-z0-9-]{0,61}[A-Za-z0-9])?)*$""",
    )

    private val SECRET_KEYS = setOf("password", "passwd", "secret")

    /** Обход дерева снапшотов в глубину; depth корневых узлов = 0. */
    fun flattenSnapshots(nodes: List<SnapshotNodeDto>): List<FlatSnapshot> {
        val out = ArrayList<FlatSnapshot>()
        fun walk(list: List<SnapshotNodeDto>, depth: Int) {
            for (n in list) {
                out.add(
                    FlatSnapshot(
                        id = n.id,
                        name = n.name,
                        description = n.description,
                        createTimeMs = n.createTimeMs,
                        state = n.state,
                        quiesced = n.quiesced,
                        depth = depth,
                    ),
                )
                walk(n.children, depth + 1)
            }
        }
        walk(nodes, 0)
        return out
    }

    /** null — ок; иначе текст ошибки (английский). */
    fun validateVmConfig(numCpus: Int?, memoryMB: Long?): String? {
        if (numCpus != null && (numCpus < 1 || numCpus > 1024)) {
            return "CPU count must be between 1 and 1024"
        }
        if (memoryMB != null) {
            if (memoryMB < 4 || memoryMB > 4194304) {
                return "Memory must be between 4 and 4194304 MB"
            }
            if (memoryMB % 4 != 0L) {
                return "Memory must be a multiple of 4 MB"
            }
        }
        return null
    }

    /** null — ок; иначе текст ошибки. */
    fun validateDisk(capacityGB: Long): String? {
        if (capacityGB < 1 || capacityGB > 60000) {
            return "Disk size must be between 1 and 60000 GB"
        }
        return null
    }

    /** Разбивает строку по запятым/пробелам/точкам с запятой, отбрасывая пустые токены. */
    fun parseServerList(raw: String): List<String> =
        raw.split(Regex("[,;\\s]+")).map { it.trim() }.filter { it.isNotEmpty() }

    /** Валидные IPv4/IPv6-адреса из строки (остальные отбрасываются). */
    fun validateDnsServers(raw: String): List<String> =
        parseServerList(raw).filter { isIpv4(it) || isIpv6(it) }

    /** Валидные IP или hostname из строки (остальные отбрасываются). */
    fun validateNtpServers(raw: String): List<String> =
        parseServerList(raw).filter { isIpv4(it) || isIpv6(it) || isHostname(it) }

    private fun isIpv4(s: String): Boolean = IPV4.matches(s)

    private fun isIpv6(s: String): Boolean = s.contains(':') && IPV6.matches(s)

    private fun isHostname(s: String): Boolean {
        if (!HOSTNAME.matches(s)) return false
        // Числовой "hostname" (например 999.1.1.1) не является именем хоста.
        val labels = s.split('.')
        return !labels.all { label -> label.isNotEmpty() && label.all { it.isDigit() } }
    }

    /** JSON-строка параметров для audit_log; секретные ключи маскируются "***". */
    fun redactParams(method: String, params: Map<String, String>): String = buildJsonObject {
        for ((k, v) in params) {
            put(k, if (isSecretKey(k)) "***" else v)
        }
    }.toString()

    private fun isSecretKey(key: String): Boolean {
        val lower = key.lowercase()
        if (lower in SECRET_KEYS) return true
        return lower.split('.', '_', '-').any { it in SECRET_KEYS } || lower.contains("password")
    }

    fun isDestructivePowerAction(action: String): Boolean {
        val a = action.trim().lowercase().removePrefix("vm.")
        return a == "poweroff" || a == "reset"
    }

    fun isSnapshotDestructive(action: String): Boolean {
        val a = action.trim().lowercase().removePrefix("snapshot.")
        return a == "revert" || a == "remove" || a == "removeall"
    }

    fun configSummary(config: VmManageConfigDto): String =
        "${config.numCpus} vCPU · ${config.memoryMB} MB"
}
