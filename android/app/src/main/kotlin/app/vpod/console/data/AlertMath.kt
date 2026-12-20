package app.vpod.console.data

import app.vpod.console.data.db.AlertEventEntity
import app.vpod.console.data.db.AlertRuleEntity
import app.vpod.console.data.db.SamplePoint
import kotlin.math.abs

/**
 * Чистые функции движка алертов (этап 8, JVM-тестируемые): сравнение порогов,
 * проверка длительности превышения, пик срабатывания, разбор важности и
 * встроенных правил. Без Android-зависимостей.
 */
object AlertMath {
    /** Встроенное правило: хост недоступен (ошибка опроса / сессии). */
    const val METRIC_HOST_DOWN = "__host_down__"

    /** Встроенное правило: критическое событие хоста (severity = ERROR). */
    const val METRIC_EVENT_CRITICAL = "__event_critical__"

    const val STATE_ACTIVE = "ACTIVE"
    const val STATE_RESOLVED = "RESOLVED"

    val COMPARATORS = listOf("gt", "gte", "lt", "lte", "eq", "ne")
    val SEVERITIES = listOf("info", "warning", "critical")

    /** Ошибки опроса, означающие недоступность хоста для встроенного правила host down. */
    val DOWN_CODES = setOf(
        "NETWORK_UNREACHABLE",
        "TIMEOUT",
        "AUTH_FAILED",
        "AUTH_LOCKED",
        "SESSION_EXPIRED",
        "TLS_HANDSHAKE",
        "TLS_UNTRUSTED",
        "TLS_PIN_MISMATCH",
    )

    /** Окно, за которое критические события превращаются в алерты (10 минут). */
    const val CRITICAL_EVENT_WINDOW_MS = 10 * 60_000L

    /** Нормализация компаратора: «>» / «gt» / «above» → «gt» и т.п. */
    fun normalizeComparator(raw: String): String = when (raw.trim().lowercase()) {
        ">", "gt", "above", "greater" -> "gt"
        ">=", "gte" -> "gte"
        "<", "lt", "below", "less" -> "lt"
        "<=", "lte" -> "lte"
        "=", "==", "eq" -> "eq"
        "!=", "ne" -> "ne"
        else -> "gt"
    }

    /** Проверка условия value <компаратор> threshold. */
    fun compare(value: Double, comparator: String, threshold: Double): Boolean {
        if (value.isNaN() || threshold.isNaN()) return false
        return when (normalizeComparator(comparator)) {
            "gt" -> value > threshold
            "gte" -> value >= threshold
            "lt" -> value < threshold
            "lte" -> value <= threshold
            "eq" -> abs(value - threshold) < 1e-9
            "ne" -> abs(value - threshold) >= 1e-9
            else -> false
        }
    }

    /**
     * Пик срабатывания: для «выше порога» — максимум, для «ниже порога» — минимум,
     * для равенства/неравенства — последнее значение.
     */
    fun peakValue(current: Double?, value: Double, comparator: String): Double {
        if (current == null) return value
        return when (normalizeComparator(comparator)) {
            "lt", "lte" -> minOf(current, value)
            "eq", "ne" -> value
            else -> maxOf(current, value)
        }
    }

    /**
     * Условие выполняется непрерывно не меньше durationSec: все точки в окне
     * [nowMs − durationSec·1000, nowMs] удовлетворяют порогу, и окно закрыто —
     * самая ранняя точка не позже начала окна + допуск (2 интервала опроса по 60 с).
     * durationSec <= 0 — достаточно последнего значения.
     */
    fun durationSatisfied(
        samples: List<SamplePoint>,
        comparator: String,
        threshold: Double,
        nowMs: Long,
        durationSec: Int,
    ): Boolean {
        if (durationSec <= 0) {
            return samples.lastOrNull()?.let { compare(it.value, comparator, threshold) } ?: false
        }
        if (samples.isEmpty()) return false
        val windowStart = nowMs - durationSec * 1000L
        val inWindow = samples.filter { it.ts >= windowStart && it.ts <= nowMs }
        if (inWindow.isEmpty()) return false
        if (!inWindow.all { compare(it.value, comparator, threshold) }) return false
        val tolerance = 2 * 60_000L
        return inWindow.minOf { it.ts } <= windowStart + tolerance
    }

    /** Критическое событие: severity ERROR (или CRITICAL). */
    fun isCriticalEvent(severity: String): Boolean {
        val s = severity.trim().lowercase()
        return s == "error" || s == "critical"
    }

    /** Ранг важности для сортировки (critical > warning > info > прочее). */
    fun severityRank(severity: String): Int = when (severity.trim().lowercase()) {
        "critical" -> 3
        "warning" -> 2
        "info" -> 1
        else -> 0
    }

    /** Встроенное правило (host down / critical event). */
    fun isSystemRule(rule: AlertRuleEntity): Boolean =
        rule.metricKey == METRIC_HOST_DOWN || rule.metricKey == METRIC_EVENT_CRITICAL

    /** Человекочитаемое условие правила: «> 85», «<= 10» и т.п. */
    fun conditionText(comparator: String, threshold: Double): String {
        val op = when (normalizeComparator(comparator)) {
            "gt" -> ">"
            "gte" -> ">="
            "lt" -> "<"
            "lte" -> "<="
            "eq" -> "="
            "ne" -> "!="
            else -> ">"
        }
        val num = if (threshold == threshold.toLong().toDouble()) {
            threshold.toLong().toString()
        } else {
            String.format(java.util.Locale.US, "%.2f", threshold)
        }
        return "$op $num"
    }

    /** Активные алерты хоста, свежие сверху. */
    fun activeFirst(events: List<AlertEventEntity>): List<AlertEventEntity> =
        events.sortedWith(
            compareBy<AlertEventEntity> { if (it.state == STATE_ACTIVE) 0 else 1 }
                .thenByDescending { it.startedAt },
        )
}
