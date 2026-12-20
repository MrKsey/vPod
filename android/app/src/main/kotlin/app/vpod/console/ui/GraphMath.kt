package app.vpod.console.ui

import app.vpod.console.R
import app.vpod.console.data.db.SamplePoint
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** Диапазон графика (раздел 9 ТЗ): 1 ч / 24 ч / 7 дн / 30 дн. */
enum class GraphRange(val labelRes: Int, val durationMs: Long) {
    HOUR(R.string.range_1h, 3_600_000L),
    DAY(R.string.range_24h, 24 * 3_600_000L),
    WEEK(R.string.range_7d, 7 * 24 * 3_600_000L),
    MONTH(R.string.range_30d, 30 * 24 * 3_600_000L),
}

/** Доступная для графика метрика хоста (ключ счётчика и единица из metric_def). */
data class GraphMetricOption(val key: String, val unit: String)

/**
 * Состояние экрана графиков (этап 6, этап 7 — ВМ): серия из Room для хоста
 * (HostSystem) или виртуальной машины (VirtualMachine), диапазон и выделение.
 * Масштабирования окна нет: на полотне всегда весь выбранный диапазон.
 */
data class GraphUi(
    val hostId: String,
    val entityType: String = "",
    val entityMorId: String = "",
    val found: Boolean = false,
    val title: String = "",
    val metricKey: String = "",
    val unit: String = "",
    val metrics: List<GraphMetricOption> = emptyList(),
    val range: GraphRange = GraphRange.HOUR,
    val fromMs: Long = 0,
    val toMs: Long = 0,
    val points: List<SamplePoint> = emptyList(),
    val segments: List<List<SamplePoint>> = emptyList(),
    // Этап 15: раздельные серии сети для совмещённого графика «Network».
    val rxPoints: List<SamplePoint> = emptyList(),
    val txPoints: List<SamplePoint> = emptyList(),
    val resolution: String = "",
    val rawPoints: Int = 0,
    val hasGaps: Boolean = false,
    val loading: Boolean = false,
    val refreshing: Boolean = false,
    val selectedTs: Long? = null,
    val error: String? = null,
)

/** Границы оси Y для графика. */
data class YBounds(val min: Double, val max: Double) {
    val span: Double get() = (max - min).coerceAtLeast(1e-9)

    /** Значение → доля 0..1 снизу вверх. */
    fun fraction(value: Double): Float = ((value - min) / span).toFloat().coerceIn(0f, 1f)
}

/**
 * Чистые функции этапа 6 (JVM-тестируемые): разрывы и сегменты серии,
 * границы оси Y, поиск ближайшей точки к касанию/перетаскиванию (с учётом
 * отступа области построения), форматирование значений/времени, порядок и
 * подписи метрик.
 */
object GraphMath {

    /** Ключевые счётчики хоста — в приоритетном порядке для списка метрик. */
    val PREFERRED_METRICS = listOf(
        "cpu.usage.average",
        "mem.usage.average",
        "net.usage.average",
        "disk.usage.average",
        "disk.maxTotalLatency.latest",
    )

    /**
     * Этап 15: счётчики, скрытые в списке метрик графика.
     * capacity-метрики убраны по замечанию пользователя; net.received/net.transmitted
     * объединены в одну метрику «Network» (ключ net.usage.average) с двумя линиями;
     * sys.uptime.latest (бессмысленный график) убран из списка метрик хоста.
     */
    val HIDDEN_METRICS = setOf(
        "cpu.capacity.usage.average",
        "mem.capacity.usage.average",
        "net.received.average",
        "net.transmitted.average",
        "sys.uptime.latest",
    )

    /** Ключ объединённой метрики сети (две серии: received и transmitted). */
    const val NETWORK_METRIC_KEY = "net.usage.average"

    /** Ожидаемый шаг точек по разрешению (совпадает с MonitorPolicy.expectedStepMs). */
    fun expectedStepMs(resolution: String): Long = when (resolution) {
        "5m" -> 300_000L
        "1h" -> 3_600_000L
        else -> 60_000L
    }

    /**
     * Порог разрыва между соседними точками: max(1.5 × медианного шага,
     * 1.5 × ожидаемого шага разрешения) — та же логика, что MonitorPolicy.hasGaps.
     */
    fun gapThresholdMs(points: List<SamplePoint>, resolution: String): Long {
        val expected = expectedStepMs(resolution)
        val deltas = ArrayList<Long>(points.size)
        for (i in 1 until points.size) {
            val d = points[i].ts - points[i - 1].ts
            if (d > 0) deltas.add(d)
        }
        if (deltas.isEmpty()) return (expected * 3) / 2
        deltas.sort()
        val median = deltas[deltas.size / 2]
        return max((median * 3) / 2, (expected * 3) / 2)
    }

    /**
     * Разбивает серию на непрерывные сегменты: разрыв (пропуск опроса)
     * начинается, если delta > порога. На графике сегменты не соединяются.
     */
    fun segments(points: List<SamplePoint>, resolution: String): List<List<SamplePoint>> {
        if (points.isEmpty()) return emptyList()
        val threshold = gapThresholdMs(points, resolution)
        val out = ArrayList<MutableList<SamplePoint>>()
        var current = ArrayList<SamplePoint>()
        current.add(points.first())
        for (i in 1 until points.size) {
            val p = points[i]
            if (p.ts - points[i - 1].ts > threshold) {
                out.add(current)
                current = ArrayList()
            }
            current.add(p)
        }
        out.add(current)
        return out
    }

    /**
     * Границы оси Y: автомасштаб по значениям с отступом 10 %;
     * для процентов — в пределах 0..100, плоская серия — окно вокруг значения.
     */
    fun yBounds(values: List<Double>, isPercent: Boolean): YBounds? {
        if (values.isEmpty()) return null
        var lo = values.min()
        var hi = values.max()
        if (lo.isNaN() || hi.isNaN() || lo.isInfinite() || hi.isInfinite()) return null
        if (isPercent) {
            lo = max(0.0, lo)
            hi = min(100.0, hi)
        }
        val span = hi - lo
        if (span < 1e-9) {
            val base = abs(hi).coerceAtLeast(1.0)
            lo -= base * 0.1
            hi += base * 0.1
            if (isPercent) {
                lo = max(0.0, lo)
                hi = min(100.0, hi)
                if (hi - lo < 1e-9) {
                    lo = 0.0
                    hi = 100.0
                }
            }
        } else {
            val pad = span * 0.1
            lo -= pad
            hi += pad
            if (isPercent) {
                lo = max(0.0, lo)
                hi = min(100.0, hi)
            } else if (values.min() >= 0.0) {
                lo = max(0.0, lo)
            }
        }
        if (hi - lo < 1e-9) hi = lo + 1.0
        return YBounds(lo, hi)
    }

    /** Индекс ближайшей к моменту ts точки в окне [fromMs, toMs] (null — точек нет). */
    fun nearestPointIndex(points: List<SamplePoint>, ts: Long, fromMs: Long, toMs: Long): Int? {
        var best = -1
        var bestDist = Long.MAX_VALUE
        for (i in points.indices) {
            val p = points[i]
            if (fromMs <= toMs && p.ts !in fromMs..toMs) continue
            val d = abs(p.ts - ts)
            if (d < bestDist) {
                bestDist = d
                best = i
            }
        }
        return if (best >= 0) best else null
    }

    /**
     * Доля X (0..1) в области построения по координате касания в пикселях
     * полотна: [leftPx] — левый отступ подписей оси Y, [plotWidthPx] — ширина
     * самой области построения (без левого и правого отступов). Касание левее
     * или правее области зажимается в 0..1 — точка выбирается точно под пальцем,
     * а не со смещением на ширину отступов.
     */
    fun plotFraction(xPx: Float, leftPx: Float, plotWidthPx: Float): Float {
        if (!xPx.isFinite() || !leftPx.isFinite() || !plotWidthPx.isFinite()) return 0f
        if (plotWidthPx <= 0f) return 0f
        return ((xPx - leftPx) / plotWidthPx).coerceIn(0f, 1f)
    }

    /** Время точки под пальцем: fromMs + fraction × (toMs − fromMs), зажато в [fromMs, toMs]. */
    fun timeAtFraction(fromMs: Long, toMs: Long, fraction: Float): Long {
        if (toMs <= fromMs) return fromMs
        val f = if (fraction.isFinite()) fraction.coerceIn(0f, 1f) else 0f
        return (fromMs + (f * (toMs - fromMs)).toDouble()).toLong().coerceIn(fromMs, toMs)
    }

    /** Индекс ближайшей к доле X точки серии в диапазоне [fromMs, toMs] (null — точек нет). */
    fun nearestPointIndexAtFraction(
        points: List<SamplePoint>,
        fraction: Float,
        fromMs: Long,
        toMs: Long,
    ): Int? {
        if (toMs <= fromMs) return null
        return nearestPointIndex(points, timeAtFraction(fromMs, toMs, fraction), fromMs, toMs)
    }

    /** Значение с единицей для оси и подсказки точки. */
    fun formatValue(value: Double, unit: String): String {
        if (value.isNaN() || value.isInfinite()) return "—"
        return when (unit) {
            // «percent» — исходное имя единицы счётчика, «pct» — нормализованное ядром.
            "pct", "percent" -> String.format(Locale.US, "%.1f%%", value)
            "kbps" -> DashboardMath.formatBytes((value * 1024).toLong()) + "/s"
            "mbps" -> DashboardMath.formatBytes((value * 1024 * 1024).toLong()) + "/s"
            "bps" -> DashboardMath.formatBytes(value.toLong()) + "/s"
            "s" -> formatSeconds(value)
            "ms" -> String.format(Locale.US, "%.1f ms", value)
            "us" -> String.format(Locale.US, "%.0f us", value)
            "mhz" -> String.format(Locale.US, "%.0f MHz", value)
            "khz" -> String.format(Locale.US, "%.0f kHz", value)
            "hz" -> String.format(Locale.US, "%.0f Hz", value)
            "mb" -> String.format(Locale.US, "%.1f MB", value)
            "kb" -> String.format(Locale.US, "%.1f KB", value)
            "bytes" -> DashboardMath.formatBytes(value.toLong())
            "w" -> String.format(Locale.US, "%.1f W", value)
            "c" -> String.format(Locale.US, "%.1f °C", value)
            "a" -> String.format(Locale.US, "%.2f A", value)
            "v" -> String.format(Locale.US, "%.2f V", value)
            "rpm" -> String.format(Locale.US, "%.0f rpm", value)
            "j" -> String.format(Locale.US, "%.1f J", value)
            "count" -> String.format(Locale.US, "%.0f", value)
            else -> String.format(Locale.US, "%.2f", value)
        }
    }

    /** Секунды в компактную запись для оси/подсказки (58d 21h, 3h 12m, 45s). */
    fun formatSeconds(seconds: Double): String {
        if (seconds.isNaN() || seconds.isInfinite() || seconds < 0) return "—"
        val total = seconds.toLong()
        val days = total / 86_400
        val hours = (total % 86_400) / 3_600
        val minutes = (total % 3_600) / 60
        val secs = total % 60
        return when {
            days > 0 -> "${days}d ${hours}h"
            hours > 0 -> "${hours}h ${minutes}m"
            minutes > 0 -> "${minutes}m ${secs}s"
            else -> "${secs}s"
        }
    }

    /**
     * Подпись значения на оси Y: для процентов число знаков после запятой
     * зависит от размаха шкалы (узкий диапазон RAM не должен давать
     * одинаковые подписи «80.8%» на всех линиях сетки).
     */
    fun formatAxisValue(value: Double, unit: String, span: Double): String {
        if (value.isNaN() || value.isInfinite()) return "—"
        if (isPercent(unit)) {
            val digits = when {
                span < 0.5 -> 2
                span < 5.0 -> 1
                else -> 0
            }
            return String.format(Locale.US, "%.${digits}f%%", value)
        }
        return formatValue(value, unit)
    }

    /**
     * Подпись времени на оси X (формат зависит от длины диапазона/окна):
     * до 6 ч — «HH:mm», до 48 ч — «dd.MM HH:mm» (иначе края суточного окна
     * дают одинаковые «HH:mm»), дальше — «dd.MM».
     */
    fun formatAxisTime(ts: Long, rangeMs: Long): String {
        val pattern = when {
            rangeMs < 10 * 60_000L -> "HH:mm:ss"
            rangeMs <= 6 * 3_600_000L -> "HH:mm"
            rangeMs <= 48 * 3_600_000L -> "dd.MM HH:mm"
            else -> "dd.MM"
        }
        return SimpleDateFormat(pattern, Locale.getDefault()).format(Date(ts))
    }

    /** Подпись времени выделенной точки. */
    fun formatPointTime(ts: Long, rangeMs: Long): String {
        val pattern = if (rangeMs <= 24 * 3_600_000L) "dd.MM HH:mm:ss" else "dd.MM HH:mm"
        return SimpleDateFormat(pattern, Locale.getDefault()).format(Date(ts))
    }

    /**
     * Порядок метрик: ключевые счётчики первыми, остальные — по алфавиту.
     * Скрытые счётчики исключаются; если у хоста есть только rx/tx сети,
     * добавляется одна объединённая метрика «Network» (без дублирования).
     */
    fun orderMetricKeys(keys: List<String>): List<String> {
        val visible = keys.filter { it !in HIDDEN_METRICS }.distinct().toMutableList()
        val hasNetRxTx = keys.any {
            it == "net.received.average" || it == "net.transmitted.average"
        }
        if (hasNetRxTx && NETWORK_METRIC_KEY !in visible) {
            visible.add(NETWORK_METRIC_KEY)
        }
        val preferred = PREFERRED_METRICS.filter { it in visible }
        val rest = visible.filter { it !in PREFERRED_METRICS }.sorted()
        return preferred + rest
    }

    /** Ресурс человекочитаемой подписи метрики (null — показать ключ счётчика). */
    fun metricLabelRes(metricKey: String): Int? = when (metricKey) {
        "cpu.usage.average" -> R.string.metric_cpu
        "mem.usage.average" -> R.string.metric_ram
        "net.usage.average" -> R.string.metric_net
        "disk.usage.average" -> R.string.metric_disk
        "disk.maxTotalLatency.latest" -> R.string.metric_disk_latency
        else -> null
    }

    /** Метрика в процентах (шкала Y ограничена 0..100). */
    fun isPercent(unit: String): Boolean = unit == "pct" || unit == "percent"
}
