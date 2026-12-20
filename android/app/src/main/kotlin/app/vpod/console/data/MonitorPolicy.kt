package app.vpod.console.data

import app.vpod.console.data.db.SamplePoint

/** Настройки хранения (Е.5). Значения по умолчанию совпадают с ТЗ. */
data class RetentionConfig(
    val rawHours: Long = MonitorPolicy.RAW_RETENTION_HOURS,
    val rollup5mDays: Long = MonitorPolicy.ROLLUP_5M_RETENTION_DAYS,
    val rollup1hDays: Long = MonitorPolicy.ROLLUP_1H_RETENTION_DAYS,
    val eventDays: Long = MonitorPolicy.EVENT_RETENTION_DAYS,
    val taskDays: Long = MonitorPolicy.TASK_RETENTION_DAYS,
    val auditDays: Long = MonitorPolicy.AUDIT_RETENTION_DAYS,
    val rawPayloadDays: Long = MonitorPolicy.RAW_PAYLOAD_RETENTION_DAYS,
    val dbSizeLimitBytes: Long = MonitorPolicy.DB_SIZE_LIMIT_BYTES,
)

/**
 * Политика этапа 3 (Приложение Е): ретеншен, backoff, свежесть,
 * выбор источника графика и прореживание. Чистые функции — без Android и БД.
 */
object MonitorPolicy {
    const val DEFAULT_POLL_INTERVAL_SEC = 60
    const val FAST_POLL_INTERVAL_SEC = 20
    const val STALE_FACTOR = 3

    // Ретеншен по умолчанию (Е.5).
    const val RAW_RETENTION_HOURS = 48L
    const val ROLLUP_5M_RETENTION_DAYS = 30L
    const val ROLLUP_1H_RETENTION_DAYS = 365L
    const val EVENT_RETENTION_DAYS = 30L
    const val TASK_RETENTION_DAYS = 30L
    const val AUDIT_RETENTION_DAYS = 90L
    const val RAW_PAYLOAD_RETENTION_DAYS = 7L
    const val DB_SIZE_LIMIT_BYTES = 300L * 1024 * 1024
    const val DELETE_BATCH = 5000

    const val FIVE_MIN_MS = 300_000L
    const val HOUR_MS = 3_600_000L
    const val DAY_MS = 86_400_000L

    // Этап 4, Е.4: политика сбора.
    /** Инвентарь (ВМ, хранилища, сеть, датчики, caps) — раз в 5 минут или по pull-to-refresh. */
    const val INVENTORY_INTERVAL_MS = 5 * 60_000L

    /** События: начальное окно 24 ч, затем инкрементально от последнего события с перекрытием. */
    const val EVENTS_INITIAL_WINDOW_MS = 24 * HOUR_MS
    const val EVENTS_OVERLAP_MS = 5 * 60_000L

    /** Быстрый опрос (только при открытом экране хоста): окно 60 с, interval 20 с. */
    const val FAST_PERF_WINDOW_MS = 60_000L

    /** Ключевые серии для 20-секундного опроса (Е.4; rx/tx — график Network). */
    val FAST_COUNTERS = listOf(
        "cpu.usage.average",
        "mem.usage.average",
        "net.usage.average",
        "net.received.average",
        "net.transmitted.average",
    )

    fun fastTickIntervalMs(): Long = FAST_POLL_INTERVAL_SEC * 1000L

    /** Пора ли обновлять инвентарь (Е.4: раз в 5 минут). */
    fun isInventoryDue(nowMs: Long, lastInventoryAt: Long?): Boolean =
        lastInventoryAt == null || nowMs - lastInventoryAt >= INVENTORY_INTERVAL_MS

    /**
     * Начало окна events.query: без курсора — последние 24 ч; с курсором —
     * от последнего события минус перекрытие 5 мин, но не старше 24 ч.
     */
    fun eventsSinceMs(nowMs: Long, lastEventTs: Long?): Long {
        val floor = nowMs - EVENTS_INITIAL_WINDOW_MS
        if (lastEventTs == null || lastEventTs <= 0) return floor
        return maxOf(lastEventTs - EVENTS_OVERLAP_MS, floor)
    }

    /** Окно быстрого опроса: последние 60 с (3 точки при interval 20 с + перекрытие). */
    fun fastPerfStartMs(nowMs: Long): Long = nowMs - FAST_PERF_WINDOW_MS

    /** Выборка графиков (Е.6): ≤6 ч — raw, ≤14 дней — 5m, больше — 1h. */
    const val RAW_MAX_RANGE_MS = 6L * HOUR_MS
    const val FIVE_MIN_MAX_RANGE_MS = 14L * DAY_MS
    const val MAX_CHART_POINTS = 400

    /** Backoff при ошибках опроса (Е.8): 60 → 120 → 300 → 600 с, максимум 30 мин. */
    private val BACKOFF_STEPS_SEC = longArrayOf(60, 120, 300, 600, 1200, 1800)

    fun backoffMs(failCount: Int): Long {
        val idx = (failCount - 1).coerceIn(0, BACKOFF_STEPS_SEC.lastIndex)
        return BACKOFF_STEPS_SEC[idx] * 1000L
    }

    /** Данные устарели: now - lastSuccessAt > 3 × pollIntervalSec (Е.8). */
    fun isStale(nowMs: Long, lastSuccessAt: Long?, pollIntervalSec: Int): Boolean {
        if (lastSuccessAt == null) return true
        val interval = pollIntervalSec.coerceAtLeast(1)
        return nowMs - lastSuccessAt > STALE_FACTOR * interval * 1000L
    }

    data class RetentionCutoffs(
        val rawBefore: Long,
        val rollup5mBefore: Long,
        val rollup1hBefore: Long,
        val eventBefore: Long,
        val taskBefore: Long,
        val auditBefore: Long,
        val rawPayloadBefore: Long,
    )

    fun retentionCutoffs(nowMs: Long, config: RetentionConfig = RetentionConfig()): RetentionCutoffs =
        RetentionCutoffs(
            rawBefore = nowMs - config.rawHours * HOUR_MS,
            rollup5mBefore = nowMs - config.rollup5mDays * DAY_MS,
            rollup1hBefore = nowMs - config.rollup1hDays * DAY_MS,
            eventBefore = nowMs - config.eventDays * DAY_MS,
            taskBefore = nowMs - config.taskDays * DAY_MS,
            auditBefore = nowMs - config.auditDays * DAY_MS,
            rawPayloadBefore = nowMs - config.rawPayloadDays * DAY_MS,
        )

    enum class Resolution(val wire: String) {
        RAW("raw"),
        FIVE_MIN("5m"),
        ONE_HOUR("1h"),
    }

    fun chooseResolution(rangeMs: Long): Resolution = when {
        rangeMs <= RAW_MAX_RANGE_MS -> Resolution.RAW
        rangeMs <= FIVE_MIN_MAX_RANGE_MS -> Resolution.FIVE_MIN
        else -> Resolution.ONE_HOUR
    }

    /** Ожидаемый шаг точек для оценки пропусков. */
    fun expectedStepMs(resolution: Resolution): Long = when (resolution) {
        Resolution.RAW -> 60_000L
        Resolution.FIVE_MIN -> FIVE_MIN_MS
        Resolution.ONE_HOUR -> HOUR_MS
    }

    /**
     * Прореживание до ~maxPoints: бакет = ceil(range / maxPoints),
     * значение — среднее точек бакета, ts — первая точка бакета.
     * Входной список должен быть отсортирован по ts.
     */
    fun aggregate(
        points: List<SamplePoint>,
        fromMs: Long,
        toMs: Long,
        maxPoints: Int = MAX_CHART_POINTS,
    ): List<SamplePoint> {
        if (maxPoints <= 0) return emptyList()
        if (points.size <= maxPoints) return points
        val range = (toMs - fromMs).coerceAtLeast(1L)
        val bucket = ((range + maxPoints - 1) / maxPoints).coerceAtLeast(1L)
        val out = ArrayList<SamplePoint>(maxPoints)
        var curBucket = Long.MIN_VALUE
        var sum = 0.0
        var count = 0
        var firstTs = 0L
        for (p in points) {
            val b = (p.ts - fromMs) / bucket
            if (b != curBucket) {
                if (count > 0) out.add(SamplePoint(firstTs, sum / count))
                curBucket = b
                sum = 0.0
                count = 0
                firstTs = p.ts
            }
            sum += p.value
            count++
        }
        if (count > 0) out.add(SamplePoint(firstTs, sum / count))
        return out
    }

    /**
     * Флаг «есть пропуски»: разрыв между соседними точками больше
     * 1.5 × медианного шага (но не меньше 1.5 × ожидаемого шага источника),
     * либо заметный пропуск в начале/конце диапазона.
     * 1.5 × expected ловит пропуск ровно одного бакета (delta = 2 × expected).
     */
    fun hasGaps(points: List<SamplePoint>, resolution: Resolution, fromMs: Long, toMs: Long): Boolean {
        if (toMs <= fromMs) return false
        if (points.isEmpty()) return true
        val expected = expectedStepMs(resolution)
        val deltas = ArrayList<Long>(points.size)
        for (i in 1 until points.size) {
            val d = points[i].ts - points[i - 1].ts
            if (d > 0) deltas.add(d)
        }
        if (deltas.isEmpty()) {
            return (toMs - fromMs) > expected * 3
        }
        deltas.sort()
        val median = deltas[deltas.size / 2]
        val threshold = maxOf((median * 3) / 2, (expected * 3) / 2)
        for (d in deltas) {
            if (d > threshold) return true
        }
        if (points.first().ts - fromMs > threshold) return true
        if (toMs - points.last().ts > threshold) return true
        return false
    }
}
