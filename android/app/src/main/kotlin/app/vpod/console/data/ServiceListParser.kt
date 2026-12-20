package app.vpod.console.data

/**
 * Разбор вывода `esxcli system service list` (этап 14): поддерживаются
 * keyvalue-формат («Service: TSM-SSH», «Running: true») и табличный
 * («Name  Enabled  Running»). Используется для карточки служб хоста.
 */
object ServiceListParser {
    data class ServiceEntry(val id: String, val running: Boolean)

    private val keyRe = Regex("""^([A-Za-z]+):\s*(.*)$""")

    fun parse(text: String): List<ServiceEntry> {
        if (text.isBlank()) return emptyList()
        val keyValue = parseKeyValue(text)
        if (keyValue.isNotEmpty()) return keyValue
        return parseTable(text)
    }

    private fun parseKeyValue(text: String): List<ServiceEntry> {
        val out = LinkedHashMap<String, Boolean>()
        var id: String? = null
        var running = false
        fun flush() {
            val cur = id
            if (cur != null) out[cur] = running
            id = null
            running = false
        }
        for (raw in text.lines()) {
            val line = raw.trim()
            if (line.isEmpty()) {
                flush()
                continue
            }
            val m = keyRe.matchEntire(line) ?: continue
            val key = m.groupValues[1].lowercase()
            val value = m.groupValues[2].trim()
            when (key) {
                "service", "name" -> {
                    if (id != null) flush()
                    id = value
                }
                "running" -> running = value.equals("true", ignoreCase = true)
            }
        }
        flush()
        return out.map { ServiceEntry(it.key, it.value) }
    }

    private fun parseTable(text: String): List<ServiceEntry> {
        val lines = text.lines().map { it.trim() }.filter { it.isNotEmpty() }
        if (lines.isEmpty()) return emptyList()
        val header = lines.first().lowercase()
        if (!header.contains("name") && !header.contains("service")) return emptyList()
        val cols = lines.first().split(Regex("""\s{2,}|\t+"""))
        val nameIdx = cols.indexOfFirst { it.contains("name", ignoreCase = true) || it.contains("service", ignoreCase = true) }
        val runIdx = cols.indexOfFirst { it.contains("running", ignoreCase = true) }
        if (nameIdx < 0) return emptyList()
        val out = ArrayList<ServiceEntry>()
        for (line in lines.drop(1)) {
            if (line.startsWith("-")) continue
            val parts = line.split(Regex("""\s{2,}|\t+"""))
            val name = parts.getOrNull(nameIdx)?.trim().orEmpty()
            if (name.isEmpty()) continue
            val running = if (runIdx >= 0) {
                parts.getOrNull(runIdx)?.trim().equals("true", ignoreCase = true)
            } else {
                line.contains("true", ignoreCase = true)
            }
            out += ServiceEntry(name, running)
        }
        return out
    }
}
